package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.readmodel.MerchantVerificationDaily;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.entity.MerchantSettlementSummary;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 商户结算查询服务的单元测试：本店账单分页（8 字段、金额原样透传）与顶部汇总（账单 net_amount 聚合 +
 * 当月核销读模型）。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① status 白名单先于查库；② 列表恒拼 merchant_id + `period_date DESC,id DESC`
 * 且**没有**日期范围过滤；③ Summary 的 null 兜底（对象/字段为 null → 0/ZERO）与「本月」起点是当月 1 日 00:00；
 * ④ 本类不做任何金额四舍五入（scale 原样）。
 */
class MerchantSettlementQueryServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final LocalDate PERIOD_DATE = LocalDate.of(2026, 12, 1);
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 2, 9, 0);
    private static final BigDecimal GROSS_AMOUNT = new BigDecimal("1000.00");
    private static final BigDecimal COMMISSION_RATE = new BigDecimal("0.1000");
    private static final BigDecimal COMMISSION_AMOUNT = new BigDecimal("100.00");
    private static final BigDecimal NET_AMOUNT = new BigDecimal("900.00");

    private MerchantSettlementMapper settlementMapper;
    private MerchantVerificationMapper verificationMapper;
    private MerchantSettlementQueryService service;

    /**
     * merchantList 会构造 LambdaQueryWrapper&lt;MerchantSettlement&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initMerchantSettlementTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantSettlement.class);
    }

    @BeforeEach
    void setUp() {
        settlementMapper = mock(MerchantSettlementMapper.class);
        verificationMapper = mock(MerchantVerificationMapper.class);
        service = new MerchantSettlementQueryService(settlementMapper, verificationMapper);
    }

    // ----------------------------------------------------------- merchantList

    @Test
    @DisplayName("L-1 正常列表：merchant_id 恒拼、period_date/id 倒序，8 字段逐一映射")
    void merchantListReturnsRows() {
        MerchantSettlement first = settlement(MerchantSettlement.STATUS_UNPAID, null);
        MerchantSettlement second = settlement(MerchantSettlement.STATUS_PAID, PAID_AT);
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<MerchantSettlementQueryService.SettlementRow> result =
                service.merchantList(MERCHANT_ID, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(List.of(
                new MerchantSettlementQueryService.SettlementRow(PERIOD_DATE, 10, GROSS_AMOUNT, COMMISSION_RATE,
                        COMMISSION_AMOUNT, NET_AMOUNT, MerchantSettlement.STATUS_UNPAID, null),
                new MerchantSettlementQueryService.SettlementRow(PERIOD_DATE, 10, GROSS_AMOUNT, COMMISSION_RATE,
                        COMMISSION_AMOUNT, NET_AMOUNT, MerchantSettlement.STATUS_PAID, PAID_AT)), result.records());

        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        assertEquals(List.of("PERIOD_DATE DESC", "ID DESC"), orderByColumns(where));
        assertFalse(hasCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertEquals(1, paramsOf(wrapper).size(), () -> "只绑定 merchant_id：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-2 status=0 过滤：wrapper 含 status = ?(0)")
    void merchantListFiltersByUnpaidStatus() {
        when(settlementMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(settlement(MerchantSettlement.STATUS_UNPAID, null))));

        service.merchantList(MERCHANT_ID, MerchantSettlement.STATUS_UNPAID, pageQuery("1", "20"));

        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = captureListWrapper();
        assertEquals(MerchantSettlement.STATUS_UNPAID, conditionValue(wrapper, "status", "="));
        assertEquals(2, paramsOf(wrapper).size(), () -> "merchant_id + status：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-3 status=1 过滤：wrapper 含 status = ?(1)")
    void merchantListFiltersByPaidStatus() {
        when(settlementMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(settlement(MerchantSettlement.STATUS_PAID, PAID_AT))));

        service.merchantList(MERCHANT_ID, MerchantSettlement.STATUS_PAID, pageQuery("1", "20"));

        assertEquals(MerchantSettlement.STATUS_PAID, conditionValue(captureListWrapper(), "status", "="));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("L-4 非法状态：PARAM_ERROR「状态不正确」，不查库")
    void merchantListRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.merchantList(MERCHANT_ID, status, pageQuery("1", "20")));

        verifyNoInteractions(settlementMapper, verificationMapper);
    }

    @Test
    @DisplayName("L-5 空页：records=[]、total=0、hasMore=false")
    void merchantListReturnsEmptyPage() {
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<MerchantSettlementQueryService.SettlementRow> result =
                service.merchantList(MERCHANT_ID, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @MethodSource("pagingCases")
    @DisplayName("L-6 分页钳制：page<1→1、size>100→100、非数字→默认")
    void merchantListClampsPaging(String page, String size, long expectedCurrent, long expectedSize) {
        when(settlementMapper.selectPage(any(), any()))
                .thenReturn(page(expectedCurrent, expectedSize, 0, List.of()));

        service.merchantList(MERCHANT_ID, null, pageQuery(page, size));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(settlementMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-7 query 为 null：NPE（query.toPage），不查库")
    void merchantListFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.merchantList(MERCHANT_ID, null, null));

        verify(settlementMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-8 merchantId 为 null：不抛异常，merchant_id 绑 null，返回空页")
    void merchantListBindsNullMerchant() {
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<MerchantSettlementQueryService.SettlementRow> result =
                service.merchantList(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = captureListWrapper();
        assertTrue(hasCondition(wrapper.getSqlSegment(), "merchant_id"),
                () -> "merchantId 为空也必须拼条件：" + wrapper.getSqlSegment());
        assertNull(conditionValue(wrapper, "merchant_id", "="));
    }

    @Test
    @DisplayName("L-9 金额原样透传：scale 3 的金额不会变成 2 位（本类不做舍入）")
    void merchantListPassesAmountsThroughWithoutRounding() {
        MerchantSettlement row = settlement(MerchantSettlement.STATUS_UNPAID, null);
        row.setGrossAmount(new BigDecimal("1000.005"));
        row.setCommissionAmount(new BigDecimal("100.001"));
        row.setNetAmount(new BigDecimal("900.004"));
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(row)));

        MerchantSettlementQueryService.SettlementRow mapped =
                service.merchantList(MERCHANT_ID, null, pageQuery("1", "20")).records().get(0);

        assertEquals(new BigDecimal("1000.005"), mapped.grossAmount());
        assertEquals(new BigDecimal("100.001"), mapped.commissionAmount());
        assertEquals(new BigDecimal("900.004"), mapped.netAmount());
        assertEquals(3, mapped.grossAmount().scale());
        assertEquals(3, mapped.netAmount().scale());
    }

    // ----------------------------------------------------------------- summary

    @Test
    @DisplayName("S-1 汇总正常：账单聚合 + 当月核销，since 取当月 1 日 00:00")
    void summaryCombinesSettlementAndVerification() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(new BigDecimal("900.00"), 2L, new BigDecimal("1800.00"), 3L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any()))
                .thenReturn(daily(10L, GROSS_AMOUNT));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(new MerchantSettlementQueryService.Summary(new BigDecimal("900.00"), 2L,
                new BigDecimal("1800.00"), 3L, 10L, GROSS_AMOUNT), summary);
        verify(settlementMapper, times(1)).selectMerchantSummary(MERCHANT_ID);
        ArgumentCaptor<LocalDateTime> sinceCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(verificationMapper, times(1)).selectTotalsSince(eq(MERCHANT_ID), sinceCaptor.capture());
        assertEquals(monthStart(), sinceCaptor.getValue(), "本月起点应为当月 1 日 00:00");
    }

    @Test
    @DisplayName("S-2 账单汇总为 null：前四项 ZERO/0，核销两项正常")
    void summaryFallsBackWhenSettlementSummaryNull() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID)).thenReturn(null);
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any()))
                .thenReturn(daily(10L, GROSS_AMOUNT));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(BigDecimal.ZERO, summary.pendingAmount());
        assertEquals(0L, summary.pendingCount());
        assertEquals(BigDecimal.ZERO, summary.paidAmount());
        assertEquals(0L, summary.paidCount());
        assertEquals(10L, summary.monthVerifiedCount());
        assertEquals(GROSS_AMOUNT, summary.monthVerifiedAmount());
    }

    @Test
    @DisplayName("S-3 核销汇总为 null：后两项 0/ZERO，账单四项正常")
    void summaryFallsBackWhenVerificationNull() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(new BigDecimal("900.00"), 2L, new BigDecimal("1800.00"), 3L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(null);

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(0L, summary.monthVerifiedCount());
        assertEquals(BigDecimal.ZERO, summary.monthVerifiedAmount());
        assertEquals(new BigDecimal("900.00"), summary.pendingAmount());
    }

    @Test
    @DisplayName("S-4 账单汇总字段为 null：四项全 0（不 NPE）")
    void summaryTreatsNullSettlementFieldsAsZero() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID)).thenReturn(summaryRow(null, null, null, null));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(daily(0L, BigDecimal.ZERO));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(BigDecimal.ZERO, summary.pendingAmount());
        assertEquals(0L, summary.pendingCount());
        assertEquals(BigDecimal.ZERO, summary.paidAmount());
        assertEquals(0L, summary.paidCount());
    }

    @Test
    @DisplayName("S-5 核销汇总字段为 null：后两项 0/ZERO")
    void summaryTreatsNullVerificationFieldsAsZero() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(BigDecimal.ZERO, 0L, BigDecimal.ZERO, 0L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(daily(null, null));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(0L, summary.monthVerifiedCount());
        assertEquals(BigDecimal.ZERO, summary.monthVerifiedAmount());
    }

    @Test
    @DisplayName("S-6 两者都为 null：6 项全 0")
    void summaryReturnsZerosWhenBothNull() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID)).thenReturn(null);
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(null);

        assertEquals(new MerchantSettlementQueryService.Summary(BigDecimal.ZERO, 0L, BigDecimal.ZERO, 0L, 0L,
                BigDecimal.ZERO), service.summary(MERCHANT_ID));
    }

    @Test
    @DisplayName("S-7 merchantId 为 null：不校验，两个 mapper 都以 null 入参各调 1 次")
    void summaryPassesNullMerchantId() {
        when(settlementMapper.selectMerchantSummary(null)).thenReturn(null);
        when(verificationMapper.selectTotalsSince(eq(null), any())).thenReturn(null);

        service.summary(null);

        verify(settlementMapper, times(1)).selectMerchantSummary(null);
        verify(verificationMapper, times(1)).selectTotalsSince(eq(null), any());
    }

    @Test
    @DisplayName("S-8 金额不做四舍五入：0.005 / 1.23456 原样返回（scale 不变）")
    void summaryPassesAmountsThroughWithoutRounding() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(new BigDecimal("0.005"), 1L, BigDecimal.ZERO, 0L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any()))
                .thenReturn(daily(1L, new BigDecimal("1.23456")));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(new BigDecimal("0.005"), summary.pendingAmount());
        assertEquals(3, summary.pendingAmount().scale());
        assertEquals(new BigDecimal("1.23456"), summary.monthVerifiedAmount());
        assertEquals(5, summary.monthVerifiedAmount().scale());
    }

    @Test
    @DisplayName("S-9 本月起点口径：since 恒为当月 1 日 00:00，笔数只来自该查询")
    void summaryUsesFirstDayOfMonthAsSince() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(BigDecimal.ZERO, 0L, BigDecimal.ZERO, 0L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(daily(7L, BigDecimal.ONE));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        ArgumentCaptor<LocalDateTime> sinceCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(verificationMapper, times(1)).selectTotalsSince(eq(MERCHANT_ID), sinceCaptor.capture());
        assertEquals(monthStart(), sinceCaptor.getValue());
        assertEquals(7L, summary.monthVerifiedCount(), "笔数只来自核销查询，不受账单状态影响");
    }

    @Test
    @DisplayName("S-10 汇总与账单状态解耦：无账单时 pending/paid 为 0，但本月核销照常")
    void summaryDecouplesFromSettlementStatus() {
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(BigDecimal.ZERO, 0L, BigDecimal.ZERO, 0L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any()))
                .thenReturn(daily(10L, GROSS_AMOUNT));

        MerchantSettlementQueryService.Summary summary = service.summary(MERCHANT_ID);

        assertEquals(BigDecimal.ZERO, summary.pendingAmount());
        assertEquals(0L, summary.pendingCount());
        assertEquals(BigDecimal.ZERO, summary.paidAmount());
        assertEquals(0L, summary.paidCount());
        assertEquals(10L, summary.monthVerifiedCount());
        assertEquals(GROSS_AMOUNT, summary.monthVerifiedAmount());
    }

    // -------------------------------------------------------------- 契约/边界

    @Test
    @DisplayName("B-1 列表行字段裁剪：SettlementRow 8 组件，无 id/merchantId/createdAt/updatedAt")
    void settlementRowHidesInternalFields() {
        List<String> components = Arrays.stream(
                        MerchantSettlementQueryService.SettlementRow.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();

        assertEquals(List.of("periodDate", "orderCount", "grossAmount", "commissionRate", "commissionAmount",
                "netAmount", "status", "paidAt"), components);
        for (String hidden : List.of("id", "merchantId", "createdAt", "updatedAt")) {
            assertFalse(components.contains(hidden), () -> "SettlementRow 不应暴露 " + hidden);
        }
    }

    @Test
    @DisplayName("B-2 只读：只调用三条查询，绝不写库")
    void serviceIsReadOnly() {
        when(settlementMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(settlement(MerchantSettlement.STATUS_UNPAID, null))));
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID))
                .thenReturn(summaryRow(BigDecimal.ZERO, 0L, BigDecimal.ZERO, 0L));
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(daily(0L, BigDecimal.ZERO));

        service.merchantList(MERCHANT_ID, null, pageQuery("1", "20"));
        service.summary(MERCHANT_ID);

        verify(settlementMapper, times(1)).selectPage(any(), any());
        verify(settlementMapper, times(1)).selectMerchantSummary(MERCHANT_ID);
        verify(settlementMapper, never()).insert(any(MerchantSettlement.class));
        verify(settlementMapper, never()).update(any(), any());
        verify(settlementMapper, never()).delete(any());
        verify(verificationMapper, times(1)).selectTotalsSince(eq(MERCHANT_ID), any());
        verifyNoMoreInteractions(verificationMapper);
    }

    @Test
    @DisplayName("B-3 校验顺序：status 校验先于 query.toPage()，非法状态报 400 而不是 NPE")
    void merchantListValidatesStatusBeforePaging() {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.merchantList(MERCHANT_ID, 9, null));

        verifyNoInteractions(settlementMapper, verificationMapper);
    }

    @Test
    @DisplayName("B-4 归属由调用方保证：两个 mapper 收到的 merchantId 都是 5")
    void merchantIdIsPassedThroughToMappers() {
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(settlementMapper.selectMerchantSummary(MERCHANT_ID)).thenReturn(null);
        when(verificationMapper.selectTotalsSince(eq(MERCHANT_ID), any())).thenReturn(null);

        service.merchantList(MERCHANT_ID, null, pageQuery("1", "20"));
        service.summary(MERCHANT_ID);

        assertEquals(MERCHANT_ID, conditionValue(captureListWrapper(), "merchant_id", "="));
        verify(settlementMapper, times(1)).selectMerchantSummary(MERCHANT_ID);
        verify(verificationMapper, times(1)).selectTotalsSince(eq(MERCHANT_ID), any());
    }

    @Test
    @DisplayName("B-5 没有日期范围过滤（现状）：wrapper 不含 period_date 的 ge/le/between")
    void merchantListHasNoDateRangeFilter() {
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.merchantList(MERCHANT_ID, null, pageQuery("1", "20"));

        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = captureListWrapper();
        String sql = wrapper.getSqlSegment();
        int orderByIndex = sql.toUpperCase().indexOf("ORDER BY");
        String filter = orderByIndex >= 0 ? sql.substring(0, orderByIndex) : sql;
        assertFalse(filter.toUpperCase().contains("PERIOD_DATE"),
                () -> "WHERE 里不应出现 period_date 区间条件：" + sql);
        assertFalse(filter.toUpperCase().contains("BETWEEN"), () -> "不支持 between：" + sql);
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<MerchantSettlement, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<MerchantSettlement, ?, ?>) wrapperCaptor.getValue();
    }

    private static Object conditionValue(AbstractWrapper<?, ?, ?> wrapper, String column, String operator) {
        String segment = wrapper.getSqlSegment();
        Matcher matcher = Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*"
                        + Pattern.quote(operator) + "\\s*#\\{[^}]*?\\.(\\w+)}")
                .matcher(segment);
        assertTrue(matcher.find(), () -> "找不到条件 " + column + operator + "：" + segment);
        return wrapper.getParamNameValuePairs().get(matcher.group(1));
    }

    private static Map<String, Object> paramsOf(AbstractWrapper<?, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static boolean hasCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "查询必须带 ORDER BY：" + where);
        String orderByPart = where.substring(orderByIndex + "ORDER BY".length())
                .replaceAll("(?i)\\s+LIMIT\\s+\\d+\\s*$", "");
        return Arrays.stream(orderByPart.split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static LocalDateTime monthStart() {
        return LocalDate.now().withDayOfMonth(1).atStartOfDay();
    }

    private static MerchantSettlement settlement(Integer status, LocalDateTime paidAt) {
        MerchantSettlement settlement = new MerchantSettlement();
        settlement.setId(1L);
        settlement.setMerchantId(MERCHANT_ID);
        settlement.setPeriodDate(PERIOD_DATE);
        settlement.setOrderCount(10);
        settlement.setGrossAmount(GROSS_AMOUNT);
        settlement.setCommissionRate(COMMISSION_RATE);
        settlement.setCommissionAmount(COMMISSION_AMOUNT);
        settlement.setNetAmount(NET_AMOUNT);
        settlement.setStatus(status);
        settlement.setPaidAt(paidAt);
        settlement.setCreatedAt(PAID_AT);
        settlement.setUpdatedAt(PAID_AT);
        return settlement;
    }

    private static MerchantSettlementSummary summaryRow(BigDecimal pendingAmount, Long pendingCount,
                                                        BigDecimal paidAmount, Long paidCount) {
        MerchantSettlementSummary summary = new MerchantSettlementSummary();
        summary.setPendingAmount(pendingAmount);
        summary.setPendingCount(pendingCount);
        summary.setPaidAmount(paidAmount);
        summary.setPaidCount(paidCount);
        return summary;
    }

    private static MerchantVerificationDaily daily(Long orderCount, BigDecimal grossAmount) {
        MerchantVerificationDaily daily = new MerchantVerificationDaily();
        daily.setMerchantId(MERCHANT_ID);
        daily.setOrderCount(orderCount);
        daily.setGrossAmount(grossAmount);
        return daily;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<MerchantSettlement> page(long current, long size, long total,
                                                 List<MerchantSettlement> records) {
        Page<MerchantSettlement> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> pagingCases() {
        return Stream.of(
                Arguments.of("0", "1000", 1L, 100L),
                Arguments.of("abc", "xyz", 1L, 20L));
    }
}
