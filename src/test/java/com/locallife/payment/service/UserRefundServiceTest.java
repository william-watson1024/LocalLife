package com.locallife.payment.service;

import com.locallife.auth.LoginUser;
import com.locallife.auth.UserContext;
import com.locallife.common.exception.GlobalExceptionHandler;
import com.locallife.order.controller.OrderLifecycleController;
import com.locallife.order.service.OrderService;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.OrderPaymentPort;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 用户退款服务的单元测试：订单归属/状态机、原因归一化、幂等回放与退款单落库字段。
 * <p>
 * 用户主动退款只有一条主链路：锁订单 → 状态判定 → 找支付流水 → 查重 → CAS 改订单 → 建退款单 →
 * 发事件。任何一步顺序错或字段错都可能重复退款/漏发事件；回放路径又必须严格对齐订单 70/80 与
 * 退款单状态。这里按 25 个规格测试点锁定异常码/文案、实体字段与 Port/Mapper 交互。
 */
class UserRefundServiceTest {

    private static final Long USER_ID = 42L;
    private static final String ORDER_NO = "NO";
    private static final BigDecimal AMOUNT = new BigDecimal("100.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private OrderPaymentPort orderPayment;
    private PaymentRecordMapper paymentRecordMapper;
    private PaymentRefundMapper refundMapper;
    private UserRefundService service;

    /**
     * 主流程会构造 PaymentRecord/PaymentRefund 两个 Lambda 查询，纯单测必须先注册两个实体的表元数据。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, PaymentRecord.class);
        TableInfoHelper.initTableInfo(assistant, PaymentRefund.class);
    }

    @BeforeEach
    void setUp() {
        orderPayment = mock(OrderPaymentPort.class);
        paymentRecordMapper = mock(PaymentRecordMapper.class);
        refundMapper = mock(PaymentRefundMapper.class);
        service = new UserRefundService(orderPayment, paymentRecordMapper, refundMapper);
    }

    private org.springframework.test.web.servlet.ResultActions preview() throws Exception {
        var controller = new OrderLifecycleController(mock(OrderService.class),
                new PaymentRefundAdapter(refundMapper, service));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        UserContext.set(new LoginUser(USER_ID, "unused"));
        try {
            return mvc.perform(get("/api/orders/{orderNo}/refund-preview", ORDER_NO)
                            .accept(org.springframework.http.MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk());
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void previewUsesPaymentAmountAndOnlyReads() throws Exception {
        when(orderPayment.findForPay(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.PAID));
        PaymentRecord paid = payment();
        paid.setAmount(new BigDecimal("80.00"));
        when(paymentRecordMapper.selectOne(any())).thenReturn(paid);
        preview().andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.eligible").value(true))
                .andExpect(jsonPath("$.data.amount").value(80.0));
        verify(orderPayment).findForPay(USER_ID, ORDER_NO);
        verify(paymentRecordMapper).selectOne(any());
        verify(refundMapper).selectOne(any());
        verifyNoMoreInteractions(orderPayment, paymentRecordMapper, refundMapper);
    }

    @ParameterizedTest
    @ValueSource(ints = {10, 30, 40, 50, 60, 70, 80, 99})
    void previewRejectsNonPaidOrdersWithoutWrites(int state) throws Exception {
        when(orderPayment.findForPay(USER_ID, ORDER_NO)).thenReturn(order(state));
        preview().andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.eligible").value(false))
                .andExpect(jsonPath("$.data.reason").isNotEmpty())
                .andExpect(jsonPath("$.data.amount").doesNotExist());
        verifyNoInteractions(paymentRecordMapper, refundMapper);
    }

    @Test
    void previewHidesMissingOrForeignOrder() throws Exception {
        preview().andExpect(jsonPath("$.code").value(ResultCode.NOT_FOUND.getCode()));
        verifyNoInteractions(paymentRecordMapper, refundMapper);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void previewFailsOnExistingRefundOrMissingPayment(boolean existing) throws Exception {
        when(orderPayment.findForPay(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.PAID));
        if (existing) {
            when(paymentRecordMapper.selectOne(any())).thenReturn(payment());
            when(refundMapper.selectOne(any())).thenReturn(refund(PaymentRefund.WAIT));
        }
        preview().andExpect(jsonPath("$.code").value(ResultCode.BIZ_ERROR.getCode()))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    // ---------------------------------------------------------------- D-1..3

    @Test
    @DisplayName("D-1 两参版本委托四参：默认原因 OTHER、说明 null，退款单 reason=USER_CANCEL")
    void twoArgApplyUsesDefaultReason() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO);

        assertEquals(new UserRefundService.RefundState(
                900L, ORDER_NO, PaymentRefund.WAIT, PaymentRefund.REASON_USER_CANCEL, AMOUNT, CREATED_AT, null, null),
                state);
        assertPublishArguments(order, "OTHER", null);
        ArgumentCaptor<PaymentRefund> insertCaptor = ArgumentCaptor.forClass(PaymentRefund.class);
        verify(refundMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(PaymentRefund.REASON_USER_CANCEL, insertCaptor.getValue().getReason());
    }

    @Test
    @DisplayName("D-2 两参版本命中 REFUNDING 回放：返回退款单状态，不查支付流水/不 insert/不 publish")
    void twoArgApplyReplaysRefundingOrder() {
        OrderSnapshot order = order(OrderStatuses.REFUNDING);
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(refundMapper.selectOne(any())).thenReturn(refund(PaymentRefund.WAIT));

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO);

        assertEquals(Integer.valueOf(PaymentRefund.WAIT), state.status());
        verifyNoInteractions(paymentRecordMapper);
        verify(orderPayment, never()).markRefunding(any());
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    @Test
    @DisplayName("D-3 两参版本订单未支付：BIZ_ERROR「订单未支付，请先取消订单」，不查流水不 insert")
    void twoArgApplyRejectsUnpaidOrder() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.WAIT_PAY));

        assertBizError(ResultCode.BIZ_ERROR, "订单未支付，请先取消订单", () -> service.apply(USER_ID, ORDER_NO));

        verifyNoInteractions(paymentRecordMapper);
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
    }

    // ---------------------------------------------------------------- A-1..6

    @Test
    @DisplayName("A-1 正常申请：退款单字段、事件快照与 RefundState 精确")
    void applyCreatesRefund() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO, null, null);

        assertEquals(new UserRefundService.RefundState(
                900L, ORDER_NO, PaymentRefund.WAIT, PaymentRefund.REASON_USER_CANCEL, AMOUNT, CREATED_AT, null, null),
                state);
        ArgumentCaptor<PaymentRefund> insertCaptor = ArgumentCaptor.forClass(PaymentRefund.class);
        verify(refundMapper, times(1)).insert(insertCaptor.capture());
        PaymentRefund inserted = insertCaptor.getValue();
        assertEquals(ORDER_NO, inserted.getOrderNo());
        assertEquals(Long.valueOf(500L), inserted.getPaymentId());
        assertEquals("MOCK", inserted.getChannel());
        assertEquals(AMOUNT, inserted.getAmount());
        assertEquals(PaymentRefund.REASON_USER_CANCEL, inserted.getReason());
        assertEquals(Integer.valueOf(PaymentRefund.WAIT), inserted.getStatus());
        assertNull(inserted.getRefundedAt());
        assertNull(inserted.getLastError());
        verify(orderPayment, times(1)).markRefunding(order);
        assertPublishArguments(order, "OTHER", null);
    }

    @Test
    @DisplayName("A-1b 退款金额/渠道取支付流水，不是订单应付金额")
    void applyUsesPaymentAmountAndChannel() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);
        PaymentRecord payment = payment();
        payment.setAmount(new BigDecimal("80.00"));
        payment.setChannel("WECHAT");
        when(paymentRecordMapper.selectOne(any())).thenReturn(payment);

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO, null, null);

        assertEquals(new BigDecimal("80.00"), state.amount());
        ArgumentCaptor<PaymentRefund> insertCaptor = ArgumentCaptor.forClass(PaymentRefund.class);
        verify(refundMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(new BigDecimal("80.00"), insertCaptor.getValue().getAmount());
        assertEquals("WECHAT", insertCaptor.getValue().getChannel());
        assertEquals(Long.valueOf(500L), insertCaptor.getValue().getPaymentId());
        ArgumentCaptor<RefundSnapshot> refundCaptor = ArgumentCaptor.forClass(RefundSnapshot.class);
        verify(orderPayment).publishRefundApplied(any(), refundCaptor.capture(), any(), any());
        assertEquals(new BigDecimal("80.00"), refundCaptor.getValue().amount());
    }

    @Test
    @DisplayName("A-1c insert 返回 0：SYSTEM_ERROR「退款单创建失败」，不发布事件不返回状态")
    void applyRejectsZeroInsertResult() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(paymentRecordMapper.selectOne(any())).thenReturn(payment());
        when(refundMapper.selectOne(any())).thenReturn(null);
        when(orderPayment.markRefunding(order)).thenReturn(true);
        when(refundMapper.insert(any(PaymentRefund.class))).thenReturn(0);

        assertBizError(ResultCode.SYSTEM_ERROR, "退款单创建失败",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    @Test
    @DisplayName("A-2 原因归一化：not_want → NOT_WANT，说明 trim；退款单 reason 仍 USER_CANCEL")
    void applyNormalizesReasonCodeAndText() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);

        service.apply(USER_ID, ORDER_NO, " not_want ", " 太贵 ");

        assertPublishArguments(order, "NOT_WANT", "太贵");
        ArgumentCaptor<PaymentRefund> insertCaptor = ArgumentCaptor.forClass(PaymentRefund.class);
        verify(refundMapper).insert(insertCaptor.capture());
        assertEquals(PaymentRefund.REASON_USER_CANCEL, insertCaptor.getValue().getReason());
    }

    @Test
    @DisplayName("A-3 非法原因码：PARAM_ERROR「退款原因不正确」，锁单零交互")
    void applyRejectsInvalidReasonCode() {
        assertBizError(ResultCode.PARAM_ERROR, "退款原因不正确",
                () -> service.apply(USER_ID, ORDER_NO, "bad", null));

        verifyNoInteractions(orderPayment, paymentRecordMapper, refundMapper);
    }

    @Test
    @DisplayName("A-4 说明超长：PARAM_ERROR「退款说明不能超过 200 字」，锁单零交互")
    void applyRejectsTooLongReasonText() {
        assertBizError(ResultCode.PARAM_ERROR, "退款说明不能超过 200 字",
                () -> service.apply(USER_ID, ORDER_NO, "OTHER", "x".repeat(201)));

        verify(orderPayment, never()).lockUserOrder(any(), any());
    }

    @Test
    @DisplayName("A-5 原因/说明为空：默认 OTHER/null；200 字说明 trim 后原样透传")
    void applyHandlesBlankReasonAndLongestText() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);

        service.apply(USER_ID, ORDER_NO, null, "   ");
        service.apply(USER_ID, ORDER_NO, "  ", "x".repeat(200));

        ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
        verify(orderPayment, times(2)).publishRefundApplied(any(), any(), codeCaptor.capture(), textCaptor.capture());
        assertEquals(List.of("OTHER", "OTHER"), codeCaptor.getAllValues());
        assertNull(textCaptor.getAllValues().get(0));
        assertEquals("x".repeat(200), textCaptor.getAllValues().get(1));
        verify(refundMapper, times(2)).insert(any(PaymentRefund.class));
    }

    @Test
    @DisplayName("A-6 订单不存在/不属于用户：NOT_FOUND「订单不存在」，后续零交互")
    void applyRejectsMissingOrder() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper, refundMapper);
    }

    // --------------------------------------------------------------- A-7..11

    @ParameterizedTest(name = "refundStatus={0}")
    @ValueSource(ints = {PaymentRefund.WAIT, PaymentRefund.FAILED, PaymentRefund.PROCESSING, PaymentRefund.MANUAL})
    @DisplayName("A-7 退款中回放：返回退款单状态；不查流水/不 mark/不 insert/不 publish")
    void applyReplaysRefundingOrder(int refundStatus) {
        OrderSnapshot order = order(OrderStatuses.REFUNDING);
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(refundMapper.selectOne(any())).thenReturn(refund(refundStatus));

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO, "NOT_WANT", "说明");

        assertEquals(Integer.valueOf(refundStatus), state.status());
        assertEquals(ORDER_NO, state.orderNo());
        verifyNoInteractions(paymentRecordMapper);
        verify(orderPayment, never()).markRefunding(any());
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    @ParameterizedTest(name = "refundStatus={0}")
    @ValueSource(ints = {PaymentRefund.DONE, PaymentRefund.MANUAL_DONE})
    @DisplayName("A-8 已退款回放：DONE/MANUAL_DONE 返回完成状态，不查流水不写库")
    void applyReplaysRefundedOrder(int refundStatus) {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.REFUNDED));
        when(refundMapper.selectOne(any())).thenReturn(refund(refundStatus));

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO, null, null);

        assertEquals(Integer.valueOf(refundStatus), state.status());
        verifyNoInteractions(paymentRecordMapper);
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
        verify(orderPayment, never()).markRefunding(any());
        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    @Test
    @DisplayName("A-8b 回放不校验金额/paymentId：不一致的快照仍按幂等成功返回（S3 当前契约）")
    void applyReplaysWithoutAmountOrPaymentConsistencyCheck() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.REFUNDED));
        PaymentRefund refund = refund(PaymentRefund.DONE);
        refund.setAmount(new BigDecimal("1.00"));
        refund.setPaymentId(999L);
        when(refundMapper.selectOne(any())).thenReturn(refund);

        UserRefundService.RefundState state = service.apply(USER_ID, ORDER_NO, null, null);

        assertEquals(Integer.valueOf(PaymentRefund.DONE), state.status());
        assertEquals(new BigDecimal("1.00"), state.amount());
        verifyNoInteractions(paymentRecordMapper);
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
    }

    @ParameterizedTest(name = "orderStatus={0}")
    @ValueSource(ints = {OrderStatuses.REFUNDING, OrderStatuses.REFUNDED})
    @DisplayName("A-9 回放缺退款单：BIZ_ERROR「退款状态异常，请联系客服」，不查流水")
    void applyRejectsMissingReplayRefund(int orderStatus) {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(orderStatus));
        when(refundMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
    }

    @ParameterizedTest(name = "refund={0}")
    @MethodSource("inconsistentReplayRefunds")
    @DisplayName("A-10 回放退款单不匹配（orderNo 不同/原因不同）：同一错误，不查流水")
    void applyRejectsInconsistentReplayRefund(PaymentRefund refund) {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.REFUNDING));
        when(refundMapper.selectOne(any())).thenReturn(refund);

        assertBizError(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
    }

    @ParameterizedTest(name = "orderStatus={0}, refundStatus={1}")
    @MethodSource("replayStatusMismatches")
    @DisplayName("A-11 回放状态错位：订单 80 + 未完成 / 订单 70 + 已完成都拒绝")
    void applyRejectsReplayStatusMismatch(int orderStatus, int refundStatus) {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(orderStatus));
        when(refundMapper.selectOne(any())).thenReturn(refund(refundStatus));

        assertBizError(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
    }

    // -------------------------------------------------------------- A-12..17

    @Test
    @DisplayName("A-12 订单未支付：BIZ_ERROR「订单未支付，请先取消订单」，不查流水")
    void applyRejectsWaitPayOrder() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.WAIT_PAY));

        assertBizError(ResultCode.BIZ_ERROR, "订单未支付，请先取消订单",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
    }

    @Test
    @DisplayName("A-13 已核销：BIZ_ERROR「订单已核销，不能退款」，不查流水")
    void applyRejectsVerifiedOrder() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.VERIFIED));

        assertBizError(ResultCode.BIZ_ERROR, "订单已核销，不能退款",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("unsupportedOrderStatuses")
    @DisplayName("A-14 其它不可退状态：分别返回对应业务文案，不查流水")
    void applyRejectsUnsupportedStatus(int status, String expectedMessage) {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(status));

        assertBizError(ResultCode.BIZ_ERROR, expectedMessage,
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
    }

    @Test
    @DisplayName("A-15 缺少成功支付流水：BIZ_ERROR「支付流水不存在，订单状态异常，请联系客服」")
    void applyRejectsMissingPaymentRecord() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(paymentRecordMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.BIZ_ERROR, "支付流水不存在，订单状态异常，请联系客服",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verify(refundMapper, never()).selectOne(any());
        verify(orderPayment, never()).markRefunding(any());
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
    }

    @Test
    @DisplayName("A-16 同 paymentId 已有退款单：BIZ_ERROR「退款状态异常，请联系客服」，不 mark 不 insert")
    void applyRejectsExistingPaymentRefund() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(paymentRecordMapper.selectOne(any())).thenReturn(payment());
        PaymentRefund existing = refund(PaymentRefund.FAILED);
        existing.setPaymentId(500L);
        when(refundMapper.selectOne(any())).thenReturn(existing);

        assertBizError(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        ArgumentCaptor<Wrapper<PaymentRefund>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(refundMapper, times(1)).selectOne(wrapperCaptor.capture());
        AbstractWrapper<PaymentRefund, ?, ?> wrapper = detailOfRefund(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactCondition(where, "order_no"));
        assertTrue(hasExactCondition(where, "payment_id"), "查重必须同时按 payment_id 过滤");
        assertEquals(2, params.size());
        assertTrue(params.containsValue(ORDER_NO));
        assertTrue(params.containsValue(500L));
        verify(orderPayment, never()).markRefunding(any());
        verify(refundMapper, never()).insert(any(PaymentRefund.class));
        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    @Test
    @DisplayName("A-17 订单状态并发变化：markRefunding=false → BIZ_ERROR「订单状态已变化，请刷新后重试」")
    void applyRejectsConcurrentOrderStatusChange() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(paymentRecordMapper.selectOne(any())).thenReturn(payment());
        when(refundMapper.selectOne(any())).thenReturn(null);
        when(orderPayment.markRefunding(order)).thenReturn(false);

        assertBizError(ResultCode.BIZ_ERROR, "订单状态已变化，请刷新后重试",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verify(refundMapper, never()).insert(any(PaymentRefund.class));
        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    // -------------------------------------------------------------- A-18..22

    @Test
    @DisplayName("A-18 退款单插入失败：同一异常原样抛出，不发布事件")
    void applyPropagatesInsertFailure() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);
        doThrow(new RuntimeException("db down")).when(refundMapper).insert(any(PaymentRefund.class));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        assertEquals("db down", thrown.getMessage());
        InOrder ordered = inOrder(orderPayment, refundMapper);
        ordered.verify(orderPayment).markRefunding(order);
        ordered.verify(refundMapper).insert(any(PaymentRefund.class));
        verify(orderPayment, never()).publishRefundApplied(any(), any(), any(), any());
    }

    @Test
    @DisplayName("A-19 发布事件失败：同一异常原样抛出，不返回状态")
    void applyPropagatesPublishFailure() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);
        RuntimeException failure = new RuntimeException("mq down");
        doThrow(failure).when(orderPayment).publishRefundApplied(any(), any(), any(), any());

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        assertSame(failure, thrown);
        InOrder ordered = inOrder(orderPayment, refundMapper);
        ordered.verify(orderPayment).markRefunding(order);
        ordered.verify(refundMapper).insert(any(PaymentRefund.class));
        ordered.verify(orderPayment).publishRefundApplied(any(), any(), any(), any());
    }

    @Test
    @DisplayName("A-20 订单状态为 null：按 0 处理，BIZ_ERROR「订单状态不支持退款」")
    void applyRejectsNullOrderStatus() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(null));

        assertBizError(ResultCode.BIZ_ERROR, "订单状态不支持退款",
                () -> service.apply(USER_ID, ORDER_NO, null, null));

        verifyNoInteractions(paymentRecordMapper);
    }

    @Test
    @DisplayName("A-21 支付流水查询条件：order_no + status=1 + ORDER BY id ASC + LIMIT 1")
    void applyQueriesEarliestSuccessfulPayment() {
        OrderSnapshot order = order(OrderStatuses.PAID);
        stubHappyPath(order);

        service.apply(USER_ID, ORDER_NO, null, null);

        ArgumentCaptor<Wrapper<PaymentRecord>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(paymentRecordMapper, times(1)).selectOne(wrapperCaptor.capture());
        AbstractWrapper<PaymentRecord, ?, ?> wrapper = detailOfRecord(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("ORDER_NO"));
        assertTrue(where.contains("STATUS"));
        assertTrue(where.contains("ORDER BY ID ASC"));
        assertTrue(where.contains("LIMIT 1"));
        assertEquals(2, params.size());
        assertTrue(params.containsValue(ORDER_NO));
        assertTrue(params.containsValue(PaymentRecord.STATUS_OK));
    }

    @Test
    @DisplayName("A-22 回放查询条件：order_no + reason=USER_CANCEL + ORDER BY id DESC + LIMIT 1")
    void applyQueriesLatestUserCancelRefundOnReplay() {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order(OrderStatuses.REFUNDING));
        when(refundMapper.selectOne(any())).thenReturn(refund(PaymentRefund.PROCESSING));

        service.apply(USER_ID, ORDER_NO, null, null);

        ArgumentCaptor<Wrapper<PaymentRefund>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(refundMapper, times(1)).selectOne(wrapperCaptor.capture());
        AbstractWrapper<PaymentRefund, ?, ?> wrapper = detailOfRefund(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("ORDER_NO"));
        assertTrue(where.contains("REASON"));
        assertTrue(where.contains("ORDER BY ID DESC"));
        assertTrue(where.contains("LIMIT 1"));
        assertEquals(2, params.size());
        assertTrue(params.containsValue(ORDER_NO));
        assertTrue(params.containsValue(PaymentRefund.REASON_USER_CANCEL));
        verifyNoInteractions(paymentRecordMapper);
    }

    // ---------------------------------------------------------------- helpers

    private void stubHappyPath(OrderSnapshot order) {
        when(orderPayment.lockUserOrder(USER_ID, ORDER_NO)).thenReturn(order);
        when(paymentRecordMapper.selectOne(any())).thenReturn(payment());
        when(refundMapper.selectOne(any())).thenReturn(null);
        when(orderPayment.markRefunding(order)).thenReturn(true);
        doAnswer(invocation -> {
            PaymentRefund refund = invocation.getArgument(0);
            refund.setId(900L);
            refund.setCreatedAt(CREATED_AT);
            return 1;
        }).when(refundMapper).insert(any(PaymentRefund.class));
    }

    private void assertPublishArguments(OrderSnapshot expectedOrder, String expectedCode, String expectedText) {
        ArgumentCaptor<OrderSnapshot> orderCaptor = ArgumentCaptor.forClass(OrderSnapshot.class);
        ArgumentCaptor<RefundSnapshot> refundCaptor = ArgumentCaptor.forClass(RefundSnapshot.class);
        ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
        verify(orderPayment, times(1)).publishRefundApplied(
                orderCaptor.capture(), refundCaptor.capture(), codeCaptor.capture(), textCaptor.capture());
        assertSame(expectedOrder, orderCaptor.getValue());
        RefundSnapshot snapshot = refundCaptor.getValue();
        assertEquals(Long.valueOf(900L), snapshot.id());
        assertEquals(ORDER_NO, snapshot.orderNo());
        assertEquals(Integer.valueOf(PaymentRefund.WAIT), snapshot.status());
        assertEquals(PaymentRefund.REASON_USER_CANCEL, snapshot.reason());
        assertEquals(AMOUNT, snapshot.amount());
        assertEquals(CREATED_AT, snapshot.createdAt());
        assertNull(snapshot.refundedAt());
        assertNull(snapshot.lastError());
        assertEquals(expectedCode, codeCaptor.getValue());
        assertEquals(expectedText, textCaptor.getValue());
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<PaymentRecord, ?, ?> detailOfRecord(Wrapper<PaymentRecord> wrapper) {
        return (AbstractWrapper<PaymentRecord, ?, ?>) wrapper;
    }

    private static AbstractWrapper<PaymentRefund, ?, ?> detailOfRefund(Wrapper<PaymentRefund> wrapper) {
        return (AbstractWrapper<PaymentRefund, ?, ?>) wrapper;
    }

    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static OrderSnapshot order(Integer status) {
        return new OrderSnapshot(100L, USER_ID, 9L, ORDER_NO, status, AMOUNT, null,
                LocalDateTime.of(2026, 12, 8, 11, 0), null);
    }

    private static PaymentRecord payment() {
        PaymentRecord payment = new PaymentRecord();
        payment.setId(500L);
        payment.setOrderNo(ORDER_NO);
        payment.setChannel("MOCK");
        payment.setAmount(AMOUNT);
        payment.setStatus(PaymentRecord.STATUS_OK);
        payment.setCreatedAt(CREATED_AT);
        return payment;
    }

    private static PaymentRefund refund(int status) {
        PaymentRefund refund = new PaymentRefund();
        refund.setId(800L);
        refund.setOrderNo(ORDER_NO);
        refund.setPaymentId(500L);
        refund.setChannel("MOCK");
        refund.setAmount(AMOUNT);
        refund.setReason(PaymentRefund.REASON_USER_CANCEL);
        refund.setStatus(status);
        refund.setCreatedAt(CREATED_AT);
        return refund;
    }

    private static Stream<Arguments> inconsistentReplayRefunds() {
        PaymentRefund wrongOrder = refund(PaymentRefund.WAIT);
        wrongOrder.setOrderNo("OTHER");
        PaymentRefund wrongReason = refund(PaymentRefund.WAIT);
        wrongReason.setReason(PaymentRefund.REASON_DUPLICATE_PAY);
        return Stream.of(
                Arguments.of(wrongOrder),
                Arguments.of(wrongReason));
    }

    private static Stream<Arguments> replayStatusMismatches() {
        return Stream.of(
                Arguments.of(OrderStatuses.REFUNDED, PaymentRefund.WAIT),
                Arguments.of(OrderStatuses.REFUNDING, PaymentRefund.DONE));
    }

    private static Stream<Arguments> unsupportedOrderStatuses() {
        return Stream.of(
                Arguments.of(OrderStatuses.CANCELLED, "订单已取消"),
                Arguments.of(OrderStatuses.TIMEOUT_CLOSED, "订单已超时"),
                Arguments.of(OrderStatuses.ABNORMAL, "订单异常，请联系客服"),
                Arguments.of(0, "订单状态不支持退款"),
                Arguments.of(99, "订单状态不支持退款"));
    }
}
