package com.locallife.order.aftersale;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.PaymentRefundQuery;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 用户售后进度查询服务的单元测试：订单归属校验、支付/退款时间线、售后原因与退款视图组装。
 * <p>
 * 只 mock 三个协作者（{@link OrderQueryService}、{@link PaymentRefundQuery}、
 * {@link OrderAfterSaleMapper}），不启 Spring、不连 DB、不造随机数据——退款任务本身的
 * 集成行为由 {@code RefundJobTest} 覆盖，这里只锁读模型的拼装语义：
 * <ul>
 *   <li>支付节点：{@code paid_at} 有值必补，缺 {@code paid_at} 时只按 20/60/70/80 兜底；</li>
 *   <li>退款节点：0 无节点、1/5 取 {@code refunded_at}、2/3/4 时间恒 null、未知状态不臆造；</li>
 *   <li>排序：按真实时间，同一时间点稳定，null 时间排最后；</li>
 *   <li>原因：只返回归属当前用户的行，code/text 原样映射；</li>
 *   <li>视图：{@link RefundSnapshot} 七个字段完整映射；</li>
 *   <li>归属：复用 {@code detail(userId, orderNo)}，异常原样上抛。</li>
 * </ul>
 */
class AfterSaleServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long OTHER_USER_ID = 8L;
    private static final String ORDER_NO = "NO202612090001";
    private static final Long REFUND_ID = 55L;
    private static final String REFUND_REASON = "不想要了";
    private static final BigDecimal AMOUNT = new BigDecimal("168.00");
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 9, 9, 0);
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 9, 10, 0);
    private static final LocalDateTime REFUNDED_AT = LocalDateTime.of(2026, 12, 9, 11, 0);
    /** 晚于退款申请时间，用于验证排序按真实时间而不是插入顺序。 */
    private static final LocalDateTime LATE_PAID_AT = LocalDateTime.of(2026, 12, 9, 12, 0);

    private OrderQueryService orderQueryService;
    private PaymentRefundQuery refundQuery;
    private OrderAfterSaleMapper afterSaleMapper;
    private AfterSaleService service;

    @BeforeEach
    void setUp() {
        orderQueryService = mock(OrderQueryService.class);
        refundQuery = mock(PaymentRefundQuery.class);
        afterSaleMapper = mock(OrderAfterSaleMapper.class);
        service = new AfterSaleService(orderQueryService, refundQuery, afterSaleMapper);
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID, PAID_AT));
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(null);
        when(afterSaleMapper.selectByOrderNo(ORDER_NO)).thenReturn(null);
    }

    // ------------------------------------------------------------- 无退款单

    @Test
    @DisplayName("T-1 无退款单 + 待支付：时间线为空，refund/userReason 都是 null")
    void emptyTimelineForUnpaidOrderWithoutRefund() {
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenReturn(order(Order.WAIT_PAY, null));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertEquals(ORDER_NO, view.orderNo());
        assertEquals(Integer.valueOf(Order.WAIT_PAY), view.orderStatus());
        assertNull(view.refund());
        assertNull(view.userReason());
        assertEquals(List.of(), view.timeline());
    }

    @Test
    @DisplayName("T-2 无退款单 + 已支付：时间线只有「订单已支付」，时间取 paid_at")
    void paidOrderWithoutRefundShowsOnlyPaidStep() {
        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertNull(view.refund());
        assertNull(view.userReason());
        assertEquals(List.of("PAID"), keys(view.timeline()));
        assertEquals("订单已支付", view.timeline().get(0).text());
        assertEquals(PAID_AT, view.timeline().get(0).time());
    }

    @ParameterizedTest(name = "{4}")
    @MethodSource("paidStepCases")
    @DisplayName("T-3 支付节点：paid_at 有值必补；缺 paid_at 时仅 20/60/70/80 按状态补；未支付不补")
    void paidStepPresenceFollowsPaidAtOrStatus(Integer status, LocalDateTime paidAt,
            boolean expectedPaidStep, LocalDateTime expectedTime, String caseName) {
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenReturn(order(status, paidAt));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertEquals(status, view.orderStatus());
        assertNull(view.refund());
        if (!expectedPaidStep) {
            assertEquals(List.of(), keys(view.timeline()));
            return;
        }
        assertEquals(List.of("PAID"), keys(view.timeline()));
        assertEquals("订单已支付", view.timeline().get(0).text());
        assertEquals(expectedTime, view.timeline().get(0).time());
    }

    // ------------------------------------------------------------- 退款状态时间线

    @ParameterizedTest(name = "{3}")
    @MethodSource("refundStatusCases")
    @DisplayName("R-1 退款状态节点：0 无节点、1/5 取 refunded_at、2/3/4 时间恒 null、未知状态不臆造")
    void refundStatusTimeline(Integer refundStatus, List<String> expectedKeys, String expectedStatusText,
            String caseName) {
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(refund(refundStatus, REFUNDED_AT, null));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);
        List<AfterSaleService.TimelineItem> timeline = view.timeline();

        assertEquals(expectedKeys, keys(timeline), () -> "时间线节点不符：" + keys(timeline));
        assertEquals("订单已支付", timeline.get(0).text());
        assertEquals(PAID_AT, timeline.get(0).time());
        assertEquals("退款申请已提交", timeline.get(1).text());
        assertEquals(CREATED_AT, timeline.get(1).time());
        assertEquals(refundStatus, view.refund().status());
        if (expectedStatusText == null) {
            assertEquals(2, timeline.size(), "该状态不应产生退款状态节点");
        } else {
            assertEquals(3, timeline.size());
            assertEquals(expectedStatusText, timeline.get(2).text());
            assertEquals(isCompleted(refundStatus) ? REFUNDED_AT : null, timeline.get(2).time());
        }
    }

    @Test
    @DisplayName("R-2 失败节点带 lastError：文案拼上渠道原因，时间仍为 null")
    void failStepIncludesChannelError() {
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.FAILED, null, "渠道超时"));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertEquals(List.of("PAID", "REFUND_APPLIED", "REFUND_FAILED"), keys(view.timeline()));
        assertEquals("退款失败，系统将自动重试：渠道超时", view.timeline().get(2).text());
        assertNull(view.timeline().get(2).time());
    }

    @ParameterizedTest(name = "lastError=[{0}]")
    @ValueSource(strings = {"", "   "})
    @DisplayName("R-3 失败节点无 lastError（空串/全空白）：只给通用文案，时间仍为 null")
    void failStepOmitsBlankError(String lastError) {
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.FAILED, null, lastError));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertEquals(List.of("PAID", "REFUND_APPLIED", "REFUND_FAILED"), keys(view.timeline()));
        assertEquals("退款失败，系统将自动重试", view.timeline().get(2).text());
        assertNull(view.timeline().get(2).time());
    }

    // ------------------------------------------------------------- 排序

    @Test
    @DisplayName("S-1 同一时间点：排序稳定，先插入的支付节点在前")
    void keepsInsertionOrderForEqualTimes() {
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID, CREATED_AT));
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.WAIT, null, null));

        List<AfterSaleService.TimelineItem> timeline = service.afterSale(USER_ID, ORDER_NO).timeline();

        assertEquals(List.of("PAID", "REFUND_APPLIED"), keys(timeline));
        assertEquals(CREATED_AT, timeline.get(0).time());
        assertEquals(CREATED_AT, timeline.get(1).time());
    }

    @Test
    @DisplayName("S-2 null 时间节点排最后：有时间的申请节点在前，两个 null 节点保持插入顺序")
    void sortsNullTimesLast() {
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID, null));
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.PROCESSING, null, null));

        List<AfterSaleService.TimelineItem> timeline = service.afterSale(USER_ID, ORDER_NO).timeline();

        assertEquals(List.of("REFUND_APPLIED", "PAID", "REFUND_PROCESSING"), keys(timeline));
        assertEquals(CREATED_AT, timeline.get(0).time());
        assertNull(timeline.get(1).time());
        assertNull(timeline.get(2).time());
    }

    @Test
    @DisplayName("S-3 按真实时间排序：退款完成早于支付也按时间归位，不按插入顺序")
    void sortsByTimeNotInsertion() {
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID, LATE_PAID_AT));
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.DONE, REFUNDED_AT, null));

        List<AfterSaleService.TimelineItem> timeline = service.afterSale(USER_ID, ORDER_NO).timeline();

        assertEquals(List.of("REFUND_APPLIED", "REFUND_DONE", "PAID"), keys(timeline));
        assertEquals(CREATED_AT, timeline.get(0).time());
        assertEquals(REFUNDED_AT, timeline.get(1).time());
        assertEquals(LATE_PAID_AT, timeline.get(2).time());
    }

    // ------------------------------------------------------------- 售后原因

    @ParameterizedTest(name = "code={0}, text={1}")
    @MethodSource("reasonCases")
    @DisplayName("U-1 售后原因：归属匹配时 code/text 原样映射")
    void mapsUserReasonForOwner(String reasonCode, String reasonText) {
        when(afterSaleMapper.selectByOrderNo(ORDER_NO))
                .thenReturn(afterSaleRow(USER_ID, reasonCode, reasonText));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertEquals(new AfterSaleService.UserReason(reasonCode, reasonText), view.userReason());
    }

    @Test
    @DisplayName("U-2 售后原因归属不符：原因被忽略，不返回给当前用户")
    void ignoresReasonOfAnotherUser() {
        when(afterSaleMapper.selectByOrderNo(ORDER_NO))
                .thenReturn(afterSaleRow(OTHER_USER_ID, OrderAfterSale.REASON_NOT_WANT, "别人的原因"));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertNull(view.userReason());
        verify(afterSaleMapper, times(1)).selectByOrderNo(ORDER_NO);
    }

    @Test
    @DisplayName("U-3 售后原因为 null：userReason 为 null，退款视图不受影响")
    void nullReasonYieldsNull() {
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.WAIT, null, null));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertNull(view.userReason());
        assertNotNull(view.refund());
    }

    // ------------------------------------------------------------- 退款视图

    @Test
    @DisplayName("V-1 RefundSnapshot → RefundView：id/status/reason/amount/createdAt/refundedAt/lastError 全映射")
    void mapsAllRefundSnapshotFields() {
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(new RefundSnapshot(
                REFUND_ID, ORDER_NO, PaymentRefundQuery.DONE, REFUND_REASON, AMOUNT,
                CREATED_AT, REFUNDED_AT, "上次失败"));

        AfterSaleService.RefundView refund = service.afterSale(USER_ID, ORDER_NO).refund();

        assertNotNull(refund);
        assertEquals(REFUND_ID, refund.id());
        assertEquals(Integer.valueOf(PaymentRefundQuery.DONE), refund.status());
        assertEquals(REFUND_REASON, refund.reason());
        assertEquals(AMOUNT, refund.amount());
        assertEquals(CREATED_AT, refund.createdAt());
        assertEquals(REFUNDED_AT, refund.refundedAt());
        assertEquals("上次失败", refund.lastError());
    }

    @Test
    @DisplayName("V-2 快照字段全 null：RefundView 保留 null，申请节点无时间排最后")
    void keepsNullRefundFields() {
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(
                new RefundSnapshot(null, ORDER_NO, null, null, null, null, null, null));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        AfterSaleService.RefundView refund = view.refund();
        assertNotNull(refund);
        assertNull(refund.id());
        assertNull(refund.status());
        assertNull(refund.reason());
        assertNull(refund.amount());
        assertNull(refund.createdAt());
        assertNull(refund.refundedAt());
        assertNull(refund.lastError());
        assertEquals(List.of("PAID", "REFUND_APPLIED"), keys(view.timeline()));
        assertNull(view.timeline().get(1).time());
    }

    @Test
    @DisplayName("V-3 三来源组装：订单 + 退款 + 售后原因同时进入视图")
    void assemblesOrderRefundAndReason() {
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.DONE, REFUNDED_AT, null));
        when(afterSaleMapper.selectByOrderNo(ORDER_NO))
                .thenReturn(afterSaleRow(USER_ID, OrderAfterSale.REASON_PLAN_CHANGED, "行程有变"));

        AfterSaleService.AfterSaleView view = service.afterSale(USER_ID, ORDER_NO);

        assertEquals(ORDER_NO, view.orderNo());
        assertEquals(Integer.valueOf(Order.PAID), view.orderStatus());
        assertEquals(new AfterSaleService.UserReason(OrderAfterSale.REASON_PLAN_CHANGED, "行程有变"),
                view.userReason());
        assertNotNull(view.refund());
        assertEquals(List.of("PAID", "REFUND_APPLIED", "REFUND_DONE"), keys(view.timeline()));
    }

    // ------------------------------------------------------------- 归属校验

    @Test
    @DisplayName("O-1 归属校验复用 detail：按入参 userId + orderNo 查询，只查一次")
    void verifiesOwnershipThroughDetail() {
        service.afterSale(USER_ID, ORDER_NO);

        verify(orderQueryService, times(1)).detail(USER_ID, ORDER_NO);
    }

    @Test
    @DisplayName("O-2 detail 抛 BizException：原样上抛，不再查退款/售后原因")
    void propagatesDetailBizException() {
        BizException failure = new BizException(ResultCode.NOT_FOUND, "订单不存在");
        when(orderQueryService.detail(USER_ID, ORDER_NO)).thenThrow(failure);

        BizException thrown = assertThrows(BizException.class, () -> service.afterSale(USER_ID, ORDER_NO));

        assertSame(failure, thrown);
        verifyNoInteractions(refundQuery, afterSaleMapper);
    }

    @Test
    @DisplayName("O-3 三个协作者各查一次：detail / latestUserRefund / selectByOrderNo，查询键都是订单号")
    void consultsCollaboratorsOnce() {
        service.afterSale(USER_ID, ORDER_NO);

        verify(orderQueryService, times(1)).detail(USER_ID, ORDER_NO);
        verify(refundQuery, times(1)).latestUserRefund(ORDER_NO);
        verify(afterSaleMapper, times(1)).selectByOrderNo(ORDER_NO);
        verifyNoMoreInteractions(orderQueryService, refundQuery, afterSaleMapper);
    }

    // ---------------------------------------------------------------- helpers

    private static Order order(Integer status, LocalDateTime paidAt) {
        Order order = new Order();
        order.setOrderNo(ORDER_NO);
        order.setUserId(USER_ID);
        order.setStatus(status);
        order.setPaidAt(paidAt);
        return order;
    }

    private static RefundSnapshot refund(Integer status, LocalDateTime refundedAt, String lastError) {
        return new RefundSnapshot(REFUND_ID, ORDER_NO, status, REFUND_REASON, AMOUNT,
                CREATED_AT, refundedAt, lastError);
    }

    private static OrderAfterSale afterSaleRow(Long userId, String reasonCode, String reasonText) {
        OrderAfterSale row = new OrderAfterSale();
        row.setOrderNo(ORDER_NO);
        row.setUserId(userId);
        row.setReasonCode(reasonCode);
        row.setReasonText(reasonText);
        return row;
    }

    private static List<String> keys(List<AfterSaleService.TimelineItem> timeline) {
        return timeline.stream().map(AfterSaleService.TimelineItem::key).toList();
    }

    private static boolean isCompleted(Integer refundStatus) {
        return refundStatus != null
                && (refundStatus == PaymentRefundQuery.DONE
                || refundStatus == PaymentRefundQuery.MANUAL_DONE);
    }

    private static Stream<Arguments> paidStepCases() {
        return Stream.of(
                Arguments.of(Order.PAID, null, true, null, "20 已支付缺 paid_at"),
                Arguments.of(Order.VERIFIED, null, true, null, "60 已核销缺 paid_at"),
                Arguments.of(Order.REFUNDING, null, true, null, "70 退款中缺 paid_at"),
                Arguments.of(Order.REFUNDED, null, true, null, "80 已退款缺 paid_at"),
                Arguments.of(Order.WAIT_PAY, null, false, null, "10 待支付不补"),
                Arguments.of(Order.CANCELLED, null, false, null, "30 已取消不补"),
                Arguments.of(Order.TIMEOUT_CLOSED, null, false, null, "40 已超时不补"),
                Arguments.of(Order.ABNORMAL, null, false, null, "50 异常不补"),
                Arguments.of((Integer) null, null, false, null, "状态为 null 不补"),
                Arguments.of(Order.WAIT_PAY, PAID_AT, true, PAID_AT, "paid_at 有值优先"),
                Arguments.of(Order.PAID, PAID_AT, true, PAID_AT, "paid_at 与状态一致"));
    }

    private static Stream<Arguments> refundStatusCases() {
        return Stream.of(
                Arguments.of(PaymentRefundQuery.WAIT,
                        List.of("PAID", "REFUND_APPLIED"), null, "0 待退款无状态节点"),
                Arguments.of(PaymentRefundQuery.DONE,
                        List.of("PAID", "REFUND_APPLIED", "REFUND_DONE"), "退款已完成", "1 已退款"),
                Arguments.of(PaymentRefundQuery.FAILED,
                        List.of("PAID", "REFUND_APPLIED", "REFUND_FAILED"),
                        "退款失败，系统将自动重试", "2 退款失败无 lastError"),
                Arguments.of(PaymentRefundQuery.PROCESSING,
                        List.of("PAID", "REFUND_APPLIED", "REFUND_PROCESSING"), "退款处理中", "3 退款中"),
                Arguments.of(PaymentRefundQuery.MANUAL,
                        List.of("PAID", "REFUND_APPLIED", "REFUND_MANUAL"),
                        "退款需人工核对，请联系客服", "4 需人工"),
                Arguments.of(PaymentRefundQuery.MANUAL_DONE,
                        List.of("PAID", "REFUND_APPLIED", "REFUND_MANUAL_DONE"),
                        "平台已确认退款，具体到账时间以渠道为准", "5 已人工处理"),
                Arguments.of(6, List.of("PAID", "REFUND_APPLIED"), null, "6 未知状态"),
                Arguments.of(99, List.of("PAID", "REFUND_APPLIED"), null, "99 未知状态"),
                Arguments.of(-1, List.of("PAID", "REFUND_APPLIED"), null, "-1 未知状态"),
                Arguments.of((Integer) null, List.of("PAID", "REFUND_APPLIED"), null, "null 状态"));
    }

    private static Stream<Arguments> reasonCases() {
        return Stream.of(
                Arguments.of(OrderAfterSale.REASON_NOT_WANT, "临时有事"),
                Arguments.of(OrderAfterSale.REASON_PLAN_CHANGED, "行程有变"),
                Arguments.of(OrderAfterSale.REASON_WRONG_PURCHASE, "买错了"),
                Arguments.of(OrderAfterSale.REASON_OTHER, null),
                Arguments.of((String) null, "没有 code"));
    }
}
