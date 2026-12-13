package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.gateway.RefundResult;
import com.locallife.payment.mapper.PaymentRefundMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 单条退款处理服务的纯单测：只覆盖 {@code RefundJobTest}（@SpringBootTest + MockPaymentGateway）无法制造的分支。
 * <p>
 * 重点是 {@code handleSettlementFailure}（渠道已成功但本地结算失败时的计数/退避/转人工兜底），以及
 * 渠道抛异常、抢到后行被删、渠道未配置、结算 ALREADY_DONE、退避位移上限、last_error 截断与回写条件。
 * 6 个 {@code @Value} 配置必须用 ReflectionTestUtils 显式注入，否则全 0 会让分支判定假通过。
 */
class RefundServiceTest {

    private static final Long REFUND_ID = 1L;
    private static final String ORDER_NO = "NO1";
    private static final String CHANNEL = "MOCK";
    private static final long BACKOFF_BASE_SECONDS = 60L;
    private static final long BACKOFF_MAX_SECONDS = 1800L;

    private static final Pattern SET_PATTERN = Pattern.compile("(?<![\\w])([a-z_]+)=#\\{[^}]*?\\.(\\w+)}");

    private PaymentGateway gateway;
    private PaymentRefundMapper refundMapper;
    private RefundSettlementService settlementService;
    private RefundService service;

    /**
     * 所有回写都会构造 LambdaUpdateWrapper&lt;PaymentRefund&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initPaymentRefundTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PaymentRefund.class);
    }

    @BeforeEach
    void setUp() {
        gateway = mock(PaymentGateway.class);
        when(gateway.channel()).thenReturn(CHANNEL);
        refundMapper = mock(PaymentRefundMapper.class);
        settlementService = mock(RefundSettlementService.class);
        service = new RefundService(List.of(gateway), refundMapper, settlementService);
        ReflectionTestUtils.setField(service, "maxRetry", 5);
        ReflectionTestUtils.setField(service, "firstQueryDelaySeconds", 60);
        ReflectionTestUtils.setField(service, "backoffBaseSeconds", BACKOFF_BASE_SECONDS);
        ReflectionTestUtils.setField(service, "backoffMaxSeconds", BACKOFF_MAX_SECONDS);
        ReflectionTestUtils.setField(service, "maxQueryTimes", 10);
        ReflectionTestUtils.setField(service, "maxSettlementFailures", 10);
    }

    // --------------------------------------------------------------- tryRefund

    @Test
    @DisplayName("T-1 claim 抢到后行被删：SKIPPED，不碰渠道也不回写（顺带锁定 claim 的配置入参）")
    void tryRefundSkipsWhenClaimedRowDisappeared() {
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(null);

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 0, 0));

        assertEquals(RefundService.Outcome.SKIPPED, outcome);
        verify(refundMapper, times(1)).claim(REFUND_ID, ORDER_NO, 5, 60);
        verify(gateway, never()).channel();
        verify(gateway, never()).refund(any(PaymentRefund.class));
        verify(refundMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("T-2 渠道未配置：FAILED 且写 status=2 / last_error「支付渠道未配置：ALIPAY」/ next_check_at=null")
    void tryRefundFailsWhenChannelMissing() {
        PaymentRefund claimed = refund(PaymentRefund.PROCESSING, 0, 0);
        claimed.setChannel("ALIPAY");
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(claimed);

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 0, 0));

        assertEquals(RefundService.Outcome.FAILED, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(2, values.get("status"));
        assertEquals("支付渠道未配置：ALIPAY", values.get("last_error"));
        assertTrue(values.containsKey("next_check_at"), "必须显式把 next_check_at 写 null");
        assertNull(values.get("next_check_at"));
        verify(gateway, never()).refund(any(PaymentRefund.class));
    }

    @Test
    @DisplayName("T-3 渠道 refund 抛异常：PROCESSING，不回写（停在 claim 写的 3），异常不外抛")
    void tryRefundTreatsChannelExceptionAsProcessing() {
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(refund(PaymentRefund.PROCESSING, 0, 0));
        when(gateway.refund(any(PaymentRefund.class))).thenThrow(new IllegalStateException("io"));

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 0, 0));

        assertEquals(RefundService.Outcome.PROCESSING, outcome);
        verify(refundMapper, never()).update(any(), any());
        verify(settlementService, never()).settle(any(), any());
    }

    @Test
    @DisplayName("T-4 本地结算抛异常：原异常原样重抛（同一实例），settle 1 次")
    void tryRefundRethrowsSettlementFailure() {
        IllegalStateException failure = new IllegalStateException("db down");
        PaymentRefund claimed = refund(PaymentRefund.PROCESSING, 0, 0);
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(claimed, refund(PaymentRefund.PROCESSING, 0, null));
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.success("ch-refund"));
        when(settlementService.settle(REFUND_ID, ORDER_NO)).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.tryRefund(refund(PaymentRefund.WAIT, 0, 0)));

        assertSame(failure, thrown);
        verify(settlementService, times(1)).settle(REFUND_ID, ORDER_NO);
    }

    @Test
    @DisplayName("T-5 渠道成功但本地已结算（ALREADY_DONE）：SUCCESS，且不产生任何回写")
    void tryRefundReturnsSuccessWhenAlreadySettled() {
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(refund(PaymentRefund.PROCESSING, 0, 0));
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.success("ch-refund"));
        when(settlementService.settle(REFUND_ID, ORDER_NO))
                .thenReturn(RefundSettlementService.Result.ALREADY_DONE);

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 0, 0));

        assertEquals(RefundService.Outcome.SUCCESS, outcome);
        verify(settlementService, times(1)).settle(REFUND_ID, ORDER_NO);
        verify(refundMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("T-6 queryCount 为 null 的 PROCESSING：按 0+1 写 query_count=1、退避 60s")
    void tryRefundHandlesNullQueryCount() {
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(refund(PaymentRefund.PROCESSING, null, 0));
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.processing("ch", "pending"));

        LocalDateTime before = LocalDateTime.now();
        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, null, 0));
        LocalDateTime after = LocalDateTime.now();

        assertEquals(RefundService.Outcome.PROCESSING, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(1, values.get("query_count"));
        assertNextCheckAtWithin(values, before, after, 60);
    }

    @Test
    @DisplayName("T-7 渠道匹配大小写不敏感：channel=\"mock\" 命中 MOCK 并走 refund() → SUCCESS")
    void tryRefundMatchesChannelIgnoringCase() {
        PaymentRefund claimed = refund(PaymentRefund.PROCESSING, 0, 0);
        claimed.setChannel("mock");
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(claimed);
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.success("ch-refund"));
        when(settlementService.settle(REFUND_ID, ORDER_NO)).thenReturn(RefundSettlementService.Result.SETTLED);

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 0, 0));

        assertEquals(RefundService.Outcome.SUCCESS, outcome);
        verify(gateway, times(1)).refund(claimed);
        verify(refundMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("T-8 claim 返回 0（别的实例/轮次已抢到）：SKIPPED，不读库、不碰渠道、不回写")
    void tryRefundSkipsWhenClaimLost() {
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(0);

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 0, 0));

        assertEquals(RefundService.Outcome.SKIPPED, outcome);
        verify(refundMapper, times(1)).claim(REFUND_ID, ORDER_NO, 5, 60);
        verify(refundMapper, never()).selectByOrderNoAndId(any(), any());
        verify(gateway, never()).channel();
        verify(gateway, never()).refund(any(PaymentRefund.class));
        verify(refundMapper, never()).update(any(), any());
        verify(settlementService, never()).settle(any(), any());
    }

    @Test
    @DisplayName("T-9 查满 10 次仍未确认：FAILED 转人工（status=4 / 指定文案 / next_check_at=null），不再写 query_count")
    void tryRefundMarksManualAtQueryLimit() {
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(refund(PaymentRefund.PROCESSING, 9, 0));
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.processing("ch", "pending"));

        RefundService.Outcome outcome = service.tryRefund(refund(PaymentRefund.WAIT, 9, 0));

        assertEquals(RefundService.Outcome.FAILED, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(PaymentRefund.MANUAL, values.get("status"));
        assertEquals("已查询 10 次仍未确认，转人工核对", values.get("last_error"));
        assertTrue(values.containsKey("next_check_at"), "转人工必须显式把 next_check_at 写 null");
        assertNull(values.get("next_check_at"));
        assertFalse(values.containsKey("query_count"), "转人工不能再走 defer 写 query_count");
        verify(settlementService, never()).settle(any(), any());
    }

    // ------------------------------------------------------------ queryPending

    @Test
    @DisplayName("Q-1 查询时行不存在：SKIPPED，不查渠道不回写")
    void queryPendingSkipsMissingRow() {
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(null);

        assertEquals(RefundService.Outcome.SKIPPED, service.queryPending(refund(PaymentRefund.PROCESSING, 0, 0)));

        verify(gateway, never()).queryRefund(any(PaymentRefund.class));
        verify(refundMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {PaymentRefund.WAIT, PaymentRefund.DONE, PaymentRefund.FAILED,
            PaymentRefund.MANUAL, PaymentRefund.MANUAL_DONE})
    @DisplayName("Q-2 查询时状态已非 3：全部 SKIPPED（幂等门槛），不查渠道")
    void queryPendingSkipsNonProcessingRows(int status) {
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(refund(status, 0, 0));

        assertEquals(RefundService.Outcome.SKIPPED, service.queryPending(refund(PaymentRefund.PROCESSING, 0, 0)));

        verify(gateway, never()).queryRefund(any(PaymentRefund.class));
        verify(refundMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("Q-3 查询时 state 为 null：SKIPPED，不查渠道")
    void queryPendingSkipsNullStatus() {
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(refund(null, 0, 0));

        assertEquals(RefundService.Outcome.SKIPPED, service.queryPending(refund(PaymentRefund.PROCESSING, 0, 0)));

        verify(gateway, never()).queryRefund(any(PaymentRefund.class));
        verify(refundMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("Q-4 查询时渠道未配置：SKIPPED（不 markFailed，与 tryRefund 不同），不回写")
    void queryPendingSkipsWhenChannelMissing() {
        PaymentRefund current = refund(PaymentRefund.PROCESSING, 0, 0);
        current.setChannel("UNKNOWN");
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);

        assertEquals(RefundService.Outcome.SKIPPED, service.queryPending(current));

        verify(gateway, never()).queryRefund(any(PaymentRefund.class));
        verify(refundMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("Q-5 渠道 queryRefund 抛异常：PROCESSING，query_count 不递增仍为 2、退避 120s")
    void queryPendingDefersAfterChannelException() {
        PaymentRefund current = refund(PaymentRefund.PROCESSING, 2, 0);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);
        when(gateway.queryRefund(any(PaymentRefund.class))).thenThrow(new RuntimeException("timeout"));

        LocalDateTime before = LocalDateTime.now();
        RefundService.Outcome outcome = service.queryPending(current);
        LocalDateTime after = LocalDateTime.now();

        assertEquals(RefundService.Outcome.PROCESSING, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(2, values.get("query_count"), "查询异常不得递增 query_count");
        assertNextCheckAtWithin(values, before, after, 120);
    }

    // ------------------------------------------------- handleSettlementFailure

    @Test
    @DisplayName("S-1 结算失败且异常无 message：last_error 只带类名，settle_fail_count=1、退避 60s")
    void settlementFailureWithoutMessage() {
        Map<String, Object> values = settlementFailure(new IllegalStateException(), null);

        assertEquals("本地结算连续失败 1 次: IllegalStateException", values.get("last_error"));
        assertEquals(1, values.get("settle_fail_count"));
        assertFalse(values.containsKey("status"), "未达上限不改变 status");
    }

    @Test
    @DisplayName("S-2 结算失败带 message：last_error 追加「: db down」，计数 1")
    void settlementFailureWithMessage() {
        Map<String, Object> values = settlementFailure(new IllegalStateException("db down"), null);

        assertEquals("本地结算连续失败 1 次: IllegalStateException: db down", values.get("last_error"));
        assertEquals(1, values.get("settle_fail_count"));
    }

    @Test
    @DisplayName("S-3 结算失败后重查为 null：原异常照抛，不回写、不 NPE")
    void settlementFailureSkipsUpdateWhenRowDisappeared() {
        assertSettlementFailureSkipsUpdate(null);
    }

    @Test
    @DisplayName("S-4 结算失败后状态已变（1 已退款）：原异常照抛，不回写已终结状态")
    void settlementFailureSkipsUpdateWhenRowSettled() {
        assertSettlementFailureSkipsUpdate(refund(PaymentRefund.DONE, 0, 0));
    }

    @Test
    @DisplayName("S-5 settleFailCount=null 的计数起点：写 1（不是 0 或 2）")
    void settlementFailureStartsCountingFromZero() {
        Map<String, Object> values = settlementFailure(new IllegalStateException("db down"), null);

        assertEquals(1, values.get("settle_fail_count"));
        assertEquals("本地结算连续失败 1 次: IllegalStateException: db down", values.get("last_error"));
    }

    @Test
    @DisplayName("S-6 未达上限的退避更新：settleFailCount=2 → 计数 3、退避 240s、status 不变")
    void settlementFailureDefersBelowLimit() {
        LocalDateTime before = LocalDateTime.now();
        Map<String, Object> values = settlementFailure(new IllegalStateException("db down"), 2);
        LocalDateTime after = LocalDateTime.now();

        assertEquals(3, values.get("settle_fail_count"));
        assertFalse(values.containsKey("status"), "未达上限不得写 status");
        assertNextCheckAtWithin(values, before, after, 240);
        assertTrue(String.valueOf(values.get("last_error")).startsWith("本地结算连续失败 3 次: "),
                () -> "文案应带第 3 次前缀：" + values.get("last_error"));
    }

    @Test
    @DisplayName("S-7 达到上限转人工：settleFailCount=9 → status=4、计数 10、next_check_at=null")
    void settlementFailureMarksManualAtLimit() {
        Map<String, Object> values = settlementFailure(new IllegalStateException("db down"), 9);

        assertEquals(4, values.get("status"));
        assertEquals(10, values.get("settle_fail_count"));
        assertTrue(values.containsKey("next_check_at"));
        assertNull(values.get("next_check_at"));
        assertTrue(String.valueOf(values.get("last_error")).startsWith("本地结算连续失败 10 次: "));
    }

    @Test
    @DisplayName("S-8 超过上限仍转人工：settleFailCount=20 → status=4、计数 21")
    void settlementFailureMarksManualAboveLimit() {
        Map<String, Object> values = settlementFailure(new IllegalStateException("db down"), 20);

        assertEquals(4, values.get("status"));
        assertEquals(21, values.get("settle_fail_count"));
        assertNull(values.get("next_check_at"));
    }

    @Test
    @DisplayName("S-9 超长 last_error：截断到 255 字符且保留前缀")
    void settlementFailureTruncatesLongError() {
        Map<String, Object> values = settlementFailure(new IllegalStateException("x".repeat(400)), null);

        String lastError = String.valueOf(values.get("last_error"));
        assertEquals(255, lastError.length());
        assertTrue(lastError.startsWith("本地结算连续失败 1 次: IllegalStateException: "),
                () -> "截断后仍应保留前缀：" + lastError);
    }

    // ------------------------------------------------- 退避 / 截断 / 回写

    /**
     * queryCount 是「已查询次数」，apply 会先 +1 得到 next，退避按 next 计算；
     * 因此 queryCount=0..5 对应 defer 的 next=1..6，期望退避 60/120/240/480/960/1800 秒。
     */
    @ParameterizedTest(name = "queryCount={0}")
    @MethodSource("backoffCases")
    @DisplayName("B-1 退避曲线：next=1..6 依次 60/120/240/480/960/1800 秒（第 6 次被上限截断）")
    void backoffGrowsAndCaps(int queryCount, long expectedSeconds) {
        PaymentRefund current = refund(PaymentRefund.PROCESSING, queryCount, 0);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);
        when(gateway.queryRefund(any(PaymentRefund.class))).thenReturn(RefundResult.processing("ch", "pending"));

        LocalDateTime before = LocalDateTime.now();
        RefundService.Outcome outcome = service.queryPending(current);
        LocalDateTime after = LocalDateTime.now();

        assertEquals(RefundService.Outcome.PROCESSING, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(queryCount + 1, values.get("query_count"));
        assertNextCheckAtWithin(values, before, after, expectedSeconds);
    }

    @Test
    @DisplayName("B-2 退避位移上限 10：defer(21) 仍为 1800s（不溢出、不为负）")
    void backoffCapsShiftAtTen() {
        ReflectionTestUtils.setField(service, "maxQueryTimes", 30);
        PaymentRefund current = refund(PaymentRefund.PROCESSING, 20, 0);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);
        when(gateway.queryRefund(any(PaymentRefund.class))).thenReturn(RefundResult.processing("ch", "pending"));

        LocalDateTime before = LocalDateTime.now();
        RefundService.Outcome outcome = service.queryPending(current);
        LocalDateTime after = LocalDateTime.now();

        assertEquals(RefundService.Outcome.PROCESSING, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(21, values.get("query_count"));
        assertNextCheckAtWithin(values, before, after, 1800);
    }

    @Test
    @DisplayName("B-3 truncate(null)：渠道 FAILED 且 message=null 时 last_error 写 null（不是空串）")
    void truncateKeepsNull() {
        PaymentRefund current = refund(PaymentRefund.PROCESSING, 0, 0);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);
        when(gateway.queryRefund(any(PaymentRefund.class))).thenReturn(RefundResult.failed(null));

        RefundService.Outcome outcome = service.queryPending(current);

        assertEquals(RefundService.Outcome.FAILED, outcome);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertTrue(values.containsKey("last_error"), "必须显式写 last_error 列");
        assertNull(values.get("last_error"));
        assertEquals(2, values.get("status"));
    }

    @Test
    @DisplayName("B-4 回写 wrapper 条件：SET 目标列 + WHERE order_no/id/status=3，update 首参为 null")
    void updateWrapperUsesOptimisticCondition() {
        PaymentRefund current = refund(PaymentRefund.PROCESSING, 0, 0);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);
        when(gateway.queryRefund(any(PaymentRefund.class))).thenReturn(RefundResult.failed("channel boom"));

        service.queryPending(current);

        ArgumentCaptor<Wrapper<PaymentRefund>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(refundMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<PaymentRefund, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String set = wrapper.getSqlSet();
        assertTrue(hasColumn(set, "status"), () -> "SET 应含 status：" + set);
        assertTrue(hasColumn(set, "last_error"), () -> "SET 应含 last_error：" + set);
        assertTrue(hasColumn(set, "next_check_at"), () -> "SET 应含 next_check_at：" + set);
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "order_no"), () -> "WHERE 应含 order_no：" + where);
        assertTrue(hasExactCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertTrue(hasExactCondition(where, "status"), () -> "WHERE 应含 status：" + where);
        assertTrue(paramsOf(wrapper).containsValue(3), () -> "WHERE status 应绑定 3：" + paramsOf(wrapper));
        assertTrue(paramsOf(wrapper).containsValue(REFUND_ID), () -> "id 应绑定 1：" + paramsOf(wrapper));
        assertTrue(paramsOf(wrapper).containsValue(ORDER_NO), () -> "order_no 应绑定 NO1：" + paramsOf(wrapper));
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("zeroRowCases")
    @DisplayName("B-5 回写影响 0 行：仍返回对应 Outcome（FAILED/PROCESSING），不抛不重试")
    void zeroAffectedRowsIsIgnored(RefundResult result, RefundService.Outcome expected) {
        PaymentRefund current = refund(PaymentRefund.PROCESSING, 0, 0);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID)).thenReturn(current);
        when(gateway.queryRefund(any(PaymentRefund.class))).thenReturn(result);
        when(refundMapper.update(any(), any())).thenReturn(0);

        assertEquals(expected, service.queryPending(current));
        verify(refundMapper, times(1)).update(any(), any());
    }

    // ---------------------------------------------------------------- helpers

    /**
     * 走「渠道成功 → settle 抛异常 → handleSettlementFailure」全链路，返回回写 wrapper 的 SET 值。
     */
    private Map<String, Object> settlementFailure(RuntimeException failure, Integer secondSettleFailCount) {
        PaymentRefund claimed = refund(PaymentRefund.PROCESSING, 0, 0);
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(claimed, refund(PaymentRefund.PROCESSING, 0, secondSettleFailCount));
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.success("ch-refund"));
        when(settlementService.settle(REFUND_ID, ORDER_NO)).thenThrow(failure);

        assertThrows(failure.getClass(), () -> service.tryRefund(refund(PaymentRefund.WAIT, 0, 0)));

        return setValues(captureUpdateWrapper());
    }

    /**
     * 结算失败后二次查询返回指定行：异常照抛，且不得回写。
     */
    private void assertSettlementFailureSkipsUpdate(PaymentRefund secondLookup) {
        RuntimeException failure = new IllegalStateException("db down");
        when(refundMapper.claim(any(), any(), anyInt(), anyInt())).thenReturn(1);
        when(refundMapper.selectByOrderNoAndId(ORDER_NO, REFUND_ID))
                .thenReturn(refund(PaymentRefund.PROCESSING, 0, 0), secondLookup);
        when(gateway.refund(any(PaymentRefund.class))).thenReturn(RefundResult.success("ch-refund"));
        when(settlementService.settle(REFUND_ID, ORDER_NO)).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.tryRefund(refund(PaymentRefund.WAIT, 0, 0)));

        assertSame(failure, thrown);
        verify(refundMapper, never()).update(any(), any());
    }

    private AbstractWrapper<PaymentRefund, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<PaymentRefund>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(refundMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<PaymentRefund, ?, ?> detailOf(Wrapper<PaymentRefund> wrapper) {
        return (AbstractWrapper<PaymentRefund, ?, ?>) wrapper;
    }

    /**
     * 把 {@code SET col=#{ew.paramNameValuePairs.MPGENVALn}} 解析成 列名 → 绑定值，避免依赖列的顺序。
     * MP 的 SET 参数是立即写入 paramNameValuePairs 的，所以这里不需要先生成 WHERE 片段。
     */
    private static Map<String, Object> setValues(AbstractWrapper<PaymentRefund, ?, ?> wrapper) {
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        Matcher matcher = SET_PATTERN.matcher(wrapper.getSqlSet());
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        assertFalse(values.isEmpty(), () -> "未能解析 SET 子句：" + wrapper.getSqlSet());
        return values;
    }

    /**
     * 取 Wrapper 的绑定参数（含 WHERE）：MP 的条件参数在生成 SQL 片段时才写入，先触发生成。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<PaymentRefund, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static boolean hasColumn(String set, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(set).find();
    }

    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static void assertNextCheckAtWithin(Map<String, Object> values, LocalDateTime before,
                                                LocalDateTime after, long expectedSeconds) {
        Object value = values.get("next_check_at");
        assertTrue(value instanceof LocalDateTime, () -> "next_check_at 应为时间，实际：" + value);
        LocalDateTime next = (LocalDateTime) value;
        assertFalse(next.isBefore(before.plusSeconds(expectedSeconds - 1)),
                () -> "next_check_at 早于预期 +" + expectedSeconds + "s：" + next);
        assertFalse(next.isAfter(after.plusSeconds(expectedSeconds + 1)),
                () -> "next_check_at 晚于预期 +" + expectedSeconds + "s：" + next);
    }

    private static PaymentRefund refund(Integer status, Integer queryCount, Integer settleFailCount) {
        PaymentRefund refund = new PaymentRefund();
        refund.setId(REFUND_ID);
        refund.setOrderNo(ORDER_NO);
        refund.setPaymentId(9L);
        refund.setChannel(CHANNEL);
        refund.setAmount(new BigDecimal("100.00"));
        refund.setReason(PaymentRefund.REASON_USER_CANCEL);
        refund.setStatus(status);
        refund.setRetryCount(0);
        refund.setQueryCount(queryCount);
        refund.setSettleFailCount(settleFailCount);
        return refund;
    }

    private static Stream<Arguments> backoffCases() {
        return Stream.of(
                Arguments.of(0, 60L),
                Arguments.of(1, 120L),
                Arguments.of(2, 240L),
                Arguments.of(3, 480L),
                Arguments.of(4, 960L),
                Arguments.of(5, 1800L));
    }

    private static Stream<Arguments> zeroRowCases() {
        return Stream.of(
                Arguments.of(RefundResult.failed("channel boom"), RefundService.Outcome.FAILED),
                Arguments.of(RefundResult.processing("ch", "pending"), RefundService.Outcome.PROCESSING));
    }
}
