package com.locallife.order.support;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.payment.OrderPaymentPort.PaidResult;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.AfterSaleSubmittedEvent;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.InventoryService;
import com.locallife.order.service.OrderUserIndex;
import com.locallife.order.service.OrderVoucherService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * M1 支付履约适配器的单元测试：订单状态机（10→20、20→70、70→80）与支付/退款事件的边界。
 * <p>
 * 适配器没有事务、没有参数校验，钱、券码、库存回补全靠条件更新和事件驱动；任何一处
 * WHERE/SET 条件写错、失败分支多一次副作用、事件字段取错来源，都会造成资损或对账缺口。
 * 因此本测试逐条锁定规格中的条件更新内容、失败分支的“无副作用”边界与事件字段来源。
 */
class OrderPaymentAdapterTest {

    private static final Long USER_ID = 7L;
    private static final Long MERCHANT_ID = 9L;
    private static final Long COUPON_ID = 500L;
    private static final Long REFUND_ID = 500L;
    private static final String ORDER_NO = "NO";
    private static final String VOUCHER_CODE = "87654321";
    private static final String INVENTORY_REASON = "USER_REFUND";
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("100.00");
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime PAY_DEADLINE = LocalDateTime.of(2026, 12, 8, 10, 30);

    private OrderMapper orderMapper;
    private OrderUserIndex orderUserIndex;
    private OrderVoucherService voucherService;
    private InventoryService inventoryService;
    private OrderItemJson orderItemJson;
    private UserCouponMapper userCouponMapper;
    private ApplicationEventPublisher events;
    private OrderPaymentAdapter adapter;

    /**
     * 纯单元测试不启动 Spring，MyBatis-Plus 解析 lambda 列名前必须先注册 Order 表元数据，
     * 否则构造 Wrapper 时直接抛 “can not find lambda cache for this entity”。
     */
    @BeforeAll
    static void initOrderTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
    }

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        orderUserIndex = mock(OrderUserIndex.class);
        voucherService = mock(OrderVoucherService.class);
        inventoryService = mock(InventoryService.class);
        orderItemJson = mock(OrderItemJson.class);
        userCouponMapper = mock(UserCouponMapper.class);
        events = mock(ApplicationEventPublisher.class);
        adapter = new OrderPaymentAdapter(
                orderMapper, orderUserIndex, voucherService, inventoryService, orderItemJson, userCouponMapper, events);
    }

    // ---------------------------------------------------------------- findForPay

    @Test
    @DisplayName("按 user_id + order_no 查单：命中时九个字段逐一复制为快照")
    void findForPayReturnsSnapshot() {
        when(orderMapper.selectOne(any())).thenReturn(fullOrder());

        OrderSnapshot snapshot = adapter.findForPay(USER_ID, ORDER_NO);

        assertEquals(fullSnapshot(), snapshot);
        verify(orderMapper, times(1)).selectOne(any());
    }

    @Test
    @DisplayName("订单不存在：返回 null，不抛异常")
    void findForPayReturnsNullWhenOrderMissing() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertNull(adapter.findForPay(USER_ID, ORDER_NO));
        verify(orderMapper, times(1)).selectOne(any());
    }

    @Test
    @DisplayName("别人的订单：防御判断返回 null，不构造快照")
    void findForPayReturnsNullForOtherUsersOrder() {
        when(orderMapper.selectOne(any())).thenReturn(order(100L, 8L, OrderStatuses.PAID));

        assertNull(adapter.findForPay(USER_ID, ORDER_NO));
    }

    @Test
    @DisplayName("实体 user_id 为空：返回 null")
    void findForPayReturnsNullWhenOrderUserIdMissing() {
        Order order = fullOrder();
        order.setUserId(null);
        when(orderMapper.selectOne(any())).thenReturn(order);

        assertNull(adapter.findForPay(USER_ID, ORDER_NO));
    }

    @Test
    @DisplayName("入参 userId 为 null：条件不抛异常，mock 返回的他人订单按不一致处理")
    void findForPayWithNullUserIdReturnsNull() {
        when(orderMapper.selectOne(any())).thenReturn(fullOrder());

        assertNull(adapter.findForPay(null, ORDER_NO));
        verify(orderMapper, times(1)).selectOne(any());
    }

    @Test
    @DisplayName("实体其余字段为空：照常返回快照，空字段原样为 null")
    void findForPayCopiesNullFields() {
        Order order = new Order();
        order.setUserId(USER_ID);
        order.setOrderNo(ORDER_NO);
        when(orderMapper.selectOne(any())).thenReturn(order);

        OrderSnapshot snapshot = adapter.findForPay(USER_ID, ORDER_NO);

        assertNotNull(snapshot);
        assertAll(
                () -> assertEquals(USER_ID, snapshot.userId()),
                () -> assertEquals(ORDER_NO, snapshot.orderNo()),
                () -> assertNull(snapshot.id()),
                () -> assertNull(snapshot.merchantId()),
                () -> assertNull(snapshot.status()),
                () -> assertNull(snapshot.payAmount()),
                () -> assertNull(snapshot.userCouponId()),
                () -> assertNull(snapshot.payDeadline()),
                () -> assertNull(snapshot.paidAt()));
    }

    @Test
    @DisplayName("查单条件只有 user_id 与 order_no，且不触碰其它协作者")
    void findForPayBuildsOwnerScopedQuery() {
        when(orderMapper.selectOne(any())).thenReturn(fullOrder());

        adapter.findForPay(USER_ID, ORDER_NO);

        ArgumentCaptor<Wrapper<Order>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper, times(1)).selectOne(captor.capture());
        AbstractWrapper<Order, ?, ?> wrapper = detailOf(captor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        String upperSql = where.toUpperCase(Locale.ROOT);

        assertAll(
                () -> assertTrue(hasExactCondition(where, "user_id"), "条件必须按 user_id 过滤"),
                () -> assertTrue(hasExactCondition(where, "order_no"), "条件必须按 order_no 过滤"),
                () -> assertTrue(params.containsValue(USER_ID)),
                () -> assertTrue(params.containsValue(ORDER_NO)),
                () -> assertEquals(2, params.size(), "只允许 user_id 与 order_no 两个绑定参数"),
                () -> assertFalse(where.contains("status"), "查单不应附加状态条件"),
                () -> assertFalse(upperSql.contains("ORDER BY"), "查单不应带 ORDER BY"),
                () -> assertFalse(upperSql.contains("LIMIT"), "查单不应带 LIMIT"));
        verifyNoInteractions(orderUserIndex, voucherService, inventoryService, orderItemJson, userCouponMapper, events);
    }

    @Test
    @DisplayName("Mapper 异常原样传播，不吞成业务异常")
    void findForPayPropagatesMapperFailure() {
        IllegalStateException failure = new IllegalStateException("db down");
        when(orderMapper.selectOne(any())).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.findForPay(USER_ID, ORDER_NO));

        assertSame(failure, thrown);
        verifyNoInteractions(events);
    }

    // ------------------------------------------------------------ lockForPayment

    @Test
    @DisplayName("支付回调：先用索引换出分片键，再按 user_id + order_no 加锁读")
    void lockForPaymentReturnsSnapshot() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(fullOrder());

        OrderSnapshot snapshot = adapter.lockForPayment(ORDER_NO);

        assertEquals(fullSnapshot(), snapshot);
        verify(orderUserIndex, times(1)).userIdOf(ORDER_NO);
        verify(orderMapper, times(1)).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("索引查不到分片键：直接返回 null，不查订单")
    void lockForPaymentReturnsNullWhenIndexMissing() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(null);

        assertNull(adapter.lockForPayment(ORDER_NO));
        verifyNoInteractions(orderMapper);
    }

    @Test
    @DisplayName("订单行不存在：返回 null")
    void lockForPaymentReturnsNullWhenOrderMissing() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        assertNull(adapter.lockForPayment(ORDER_NO));
    }

    @Test
    @DisplayName("索引异常原样传播，且不会继续查订单")
    void lockForPaymentPropagatesIndexFailure() {
        RuntimeException failure = new RuntimeException("redis down");
        when(orderUserIndex.userIdOf(ORDER_NO)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> adapter.lockForPayment(ORDER_NO));

        assertSame(failure, thrown);
        verifyNoInteractions(orderMapper);
    }

    @Test
    @DisplayName("实体空字段原样进入快照")
    void lockForPaymentCopiesNullFields() {
        Order order = new Order();
        order.setUserId(USER_ID);
        order.setOrderNo(ORDER_NO);
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);

        OrderSnapshot snapshot = adapter.lockForPayment(ORDER_NO);

        assertNotNull(snapshot);
        assertAll(
                () -> assertEquals(USER_ID, snapshot.userId()),
                () -> assertEquals(ORDER_NO, snapshot.orderNo()),
                () -> assertNull(snapshot.id()),
                () -> assertNull(snapshot.status()),
                () -> assertNull(snapshot.payAmount()),
                () -> assertNull(snapshot.paidAt()));
    }

    // ------------------------------------------------------------------ markPaid

    @Test
    @DisplayName("支付成功：条件更新 10→20、预占券码、转券已用并发布 PAID 事件")
    void markPaidTransitionsToPaidAndPublishesEvent() {
        Order order = waitPayOrder();
        stubSuccessfulPayment(order);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        LambdaUpdateWrapper<Order> wrapper = captureUpdateWrapper();
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();

        assertAll(
                () -> assertEquals(new PaidResult(true, null), result),
                () -> assertTrue(where.contains("user_id")),
                () -> assertTrue(where.contains("order_no")),
                () -> assertTrue(where.contains("status")),
                () -> assertTrue(set.contains("status"), "SET 必须写入目标状态"),
                () -> assertTrue(set.contains("paid_at"), "SET 必须写入支付时间"),
                () -> assertTrue(set.contains("voucher_code"), "SET 必须写入券码"),
                () -> assertTrue(params.containsValue(USER_ID)),
                () -> assertTrue(params.containsValue(ORDER_NO)),
                () -> assertTrue(params.containsValue(OrderStatuses.WAIT_PAY), "WHERE 必须限定 10"),
                () -> assertTrue(params.containsValue(OrderStatuses.PAID), "SET 必须写 20"),
                () -> assertTrue(params.containsValue(PAID_AT)),
                () -> assertTrue(params.containsValue(VOUCHER_CODE)));
        verify(voucherService, times(1)).reserve(same(order));
        verify(userCouponMapper, times(1)).markUsed(ORDER_NO, USER_ID);

        MerchantOrderEvent event = captureMerchantOrderEvent();
        assertAll(
                () -> assertEquals(MerchantOrderEvent.Type.PAID, event.type()),
                () -> assertEquals(ORDER_NO, event.orderNo()),
                () -> assertSame(order, event.order()),
                () -> assertEquals(OrderStatuses.PAID, event.order().getStatus()),
                () -> assertEquals(PAID_AT, event.order().getPaidAt()),
                () -> assertEquals(VOUCHER_CODE, event.order().getVoucherCode(), "事件必须带本次预占的新券码"),
                () -> assertNull(event.refund()));

        InOrder ordered = inOrder(orderMapper, voucherService, userCouponMapper, events);
        ordered.verify(orderMapper).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        ordered.verify(voucherService).reserve(same(order));
        ordered.verify(orderMapper).update(isNull(), any());
        ordered.verify(userCouponMapper).markUsed(ORDER_NO, USER_ID);
        ordered.verify(events).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("订单已关闭时条件更新 0 行：返回 paid=false 和最新快照，不转券不发事件")
    void markPaidReturnsLatestSnapshotWhenConditionalUpdateMisses() {
        Order locked = waitPayOrder();
        Order closed = order(100L, USER_ID, OrderStatuses.TIMEOUT_CLOSED);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked, closed);
        when(voucherService.reserve(locked)).thenReturn(VOUCHER_CODE);
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        assertAll(
                () -> assertFalse(result.paid()),
                () -> assertNotNull(result.current()),
                () -> assertEquals(OrderStatuses.TIMEOUT_CLOSED, result.current().status()),
                () -> assertEquals(ORDER_NO, result.current().orderNo()));
        verify(orderMapper, times(2)).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        verify(orderMapper, times(1)).update(isNull(), any());
        verify(voucherService, times(1)).release(VOUCHER_CODE);
        verify(userCouponMapper, never()).markUsed(anyString(), any());
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("订单不存在：直接返回 paid=false、current=null，不预占券码")
    void markPaidReturnsFalseWhenOrderMissing() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        assertAll(
                () -> assertFalse(result.paid()),
                () -> assertNull(result.current()));
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(voucherService, userCouponMapper, events);
    }

    @Test
    @DisplayName("锁到的订单已不是待支付：不占号、不更新，直接返回当前快照")
    void markPaidSkipsReserveWhenOrderNoLongerWaitPay() {
        Order closed = order(100L, USER_ID, OrderStatuses.TIMEOUT_CLOSED);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(closed);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        assertAll(
                () -> assertFalse(result.paid()),
                () -> assertEquals(OrderStatuses.TIMEOUT_CLOSED, result.current().status()));
        verifyNoInteractions(voucherService);
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @Test
    @DisplayName("快照为 null：抛 NullPointerException，不读订单、不碰券与事件")
    void markPaidRejectsNullSnapshot() {
        assertThrows(NullPointerException.class, () -> adapter.markPaid(null, PAID_AT));
        verifyNoInteractions(orderMapper, voucherService, userCouponMapper, events);
    }

    @Test
    @DisplayName("更新 0 行且二次读取为 null：返回 paid=false、current=null，契约允许")
    void markPaidReturnsNullCurrentWhenRereadMisses() {
        Order locked = waitPayOrder();
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked).thenReturn(null);
        when(voucherService.reserve(locked)).thenReturn(VOUCHER_CODE);
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        assertAll(
                () -> assertFalse(result.paid()),
                () -> assertNull(result.current()));
        verify(orderMapper, times(2)).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        verify(voucherService, times(1)).release(VOUCHER_CODE);
    }

    @Test
    @DisplayName("预占券码失败：异常原样抛出，条件更新与事件都不执行")
    void markPaidPropagatesVoucherReserveFailure() {
        Order locked = waitPayOrder();
        IllegalStateException failure = new IllegalStateException("生成券码失败");
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked);
        when(voucherService.reserve(locked)).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.markPaid(paySnapshot(), PAID_AT));

        assertAll(
                () -> assertSame(failure, thrown),
                () -> assertEquals("生成券码失败", thrown.getMessage()));
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {500L})
    @DisplayName("券未转成功只记日志：有券/无券都返回 paid=true 并发 PAID 事件")
    void markPaidSucceedsEvenWhenCouponNotMarked(Long couponId) {
        Order locked = order(100L, USER_ID, OrderStatuses.WAIT_PAY);
        locked.setUserCouponId(couponId);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked);
        when(voucherService.reserve(locked)).thenReturn(VOUCHER_CODE);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(userCouponMapper.markUsed(ORDER_NO, USER_ID)).thenReturn(0);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        assertTrue(result.paid());
        verify(userCouponMapper, times(1)).markUsed(ORDER_NO, USER_ID);
        assertEquals(MerchantOrderEvent.Type.PAID, captureMerchantOrderEvent().type());
    }

    @Test
    @DisplayName("条件更新命中 2 行也按成功处理：只有 0 行才视为未支付")
    void markPaidTreatsNonZeroRowCountAsSuccess() {
        Order locked = waitPayOrder();
        stubSuccessfulPayment(locked);
        when(orderMapper.update(isNull(), any())).thenReturn(2);

        PaidResult result = adapter.markPaid(paySnapshot(), PAID_AT);

        assertTrue(result.paid());
        assertEquals(MerchantOrderEvent.Type.PAID, captureMerchantOrderEvent().type());
    }

    @Test
    @DisplayName("paidAt 为 null：仍返回 paid=true，事件里的支付时间为 null")
    void markPaidAcceptsNullPaidAt() {
        Order locked = waitPayOrder();
        stubSuccessfulPayment(locked);

        PaidResult result = adapter.markPaid(paySnapshot(), null);

        MerchantOrderEvent event = captureMerchantOrderEvent();
        assertAll(
                () -> assertTrue(result.paid()),
                () -> assertNull(event.order().getPaidAt()));
    }

    // ------------------------------------------------------------- lockUserOrder

    @Test
    @DisplayName("用户退款申请：按 user_id + order_no 加锁读并返回快照")
    void lockUserOrderReturnsSnapshot() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(fullOrder());

        OrderSnapshot snapshot = adapter.lockUserOrder(USER_ID, ORDER_NO);

        assertEquals(fullSnapshot(), snapshot);
        verify(orderMapper, times(1)).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        verifyNoInteractions(orderUserIndex, events);
    }

    @Test
    @DisplayName("订单不存在：返回 null")
    void lockUserOrderReturnsNullWhenMissing() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        assertNull(adapter.lockUserOrder(USER_ID, ORDER_NO));
    }

    @Test
    @DisplayName("别人的订单：防御判断返回 null")
    void lockUserOrderReturnsNullForOtherUsersOrder() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(100L, 8L, OrderStatuses.PAID));

        assertNull(adapter.lockUserOrder(USER_ID, ORDER_NO));
    }

    @Test
    @DisplayName("实体 user_id 为空：返回 null")
    void lockUserOrderReturnsNullWhenOrderUserIdMissing() {
        Order order = fullOrder();
        order.setUserId(null);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);

        assertNull(adapter.lockUserOrder(USER_ID, ORDER_NO));
    }

    @Test
    @DisplayName("入参 userId 为 null：照常发起查询，不抛异常")
    void lockUserOrderWithNullUserIdQueriesNormally() {
        when(orderMapper.selectByOrderNoForUpdate(null, ORDER_NO)).thenReturn(null);

        assertNull(adapter.lockUserOrder(null, ORDER_NO));
        verify(orderMapper, times(1)).selectByOrderNoForUpdate(null, ORDER_NO);
    }

    @Test
    @DisplayName("Mapper 异常原样传播")
    void lockUserOrderPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> adapter.lockUserOrder(USER_ID, ORDER_NO));

        assertSame(failure, thrown);
    }

    // ------------------------------------------------------------- markRefunding

    @Test
    @DisplayName("退款申请：条件更新 20→70 命中一行返回 true")
    void markRefundingReturnsTrueWhenOneRowUpdated() {
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        boolean updated = adapter.markRefunding(refundingSnapshot());

        LambdaUpdateWrapper<Order> wrapper = captureUpdateWrapper();
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();

        assertTrue(updated);
        assertAll(
                () -> assertTrue(hasExactCondition(where, "user_id")),
                () -> assertTrue(hasExactCondition(where, "id"), "WHERE 必须按独立主键 id 定位，不能被 user_id 命中"),
                () -> assertTrue(where.contains("status")),
                () -> assertTrue(set.contains("status")),
                () -> assertTrue(params.containsValue(USER_ID)),
                () -> assertTrue(params.containsValue(100L)),
                () -> assertTrue(params.containsValue(OrderStatuses.PAID)),
                () -> assertTrue(params.containsValue(OrderStatuses.REFUNDING)));
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("状态已被并发改过：影响 0 行返回 false")
    void markRefundingReturnsFalseWhenNoRowUpdated() {
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        assertFalse(adapter.markRefunding(refundingSnapshot()));
    }

    @Test
    @DisplayName("影响 2 行属于异常情况：返回 false，不能当成功")
    void markRefundingReturnsFalseWhenMultipleRowsUpdated() {
        when(orderMapper.update(isNull(), any())).thenReturn(2);

        assertFalse(adapter.markRefunding(refundingSnapshot()));
    }

    @Test
    @DisplayName("快照 id 为 null：条件仍可构造，不抛异常")
    void markRefundingAcceptsNullSnapshotId() {
        OrderSnapshot snapshot = new OrderSnapshot(
                null, USER_ID, MERCHANT_ID, ORDER_NO, OrderStatuses.PAID, PAY_AMOUNT, COUPON_ID, PAY_DEADLINE, null);
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        assertTrue(adapter.markRefunding(snapshot));
        verify(orderMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("快照为 null：抛 NullPointerException，Mapper 无交互")
    void markRefundingRejectsNullSnapshot() {
        assertThrows(NullPointerException.class, () -> adapter.markRefunding(null));
        verifyNoInteractions(orderMapper);
    }

    @Test
    @DisplayName("Mapper 异常原样传播")
    void markRefundingPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(orderMapper.update(isNull(), any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> adapter.markRefunding(refundingSnapshot()));

        assertSame(failure, thrown);
    }

    // ---------------------------------------------------- publishRefundApplied

    @Test
    @DisplayName("退款申请成功：先发商家读模型事件，再发售后原因事件，订单实体状态置 70")
    void publishRefundAppliedPublishesBothEvents() {
        Order entity = order(100L, USER_ID, OrderStatuses.PAID);
        RefundSnapshot refund = refund();
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(entity);

        adapter.publishRefundApplied(refundAppliedSnapshot(), refund, "QUALITY", "质量问题");

        List<Object> published = captureEvents(2);
        MerchantOrderEvent merchantEvent = (MerchantOrderEvent) published.get(0);
        AfterSaleSubmittedEvent afterSaleEvent = (AfterSaleSubmittedEvent) published.get(1);

        assertAll(
                () -> assertEquals(MerchantOrderEvent.Type.REFUND_APPLIED, merchantEvent.type()),
                () -> assertEquals(ORDER_NO, merchantEvent.orderNo()),
                () -> assertSame(entity, merchantEvent.order()),
                () -> assertEquals(OrderStatuses.REFUNDING, merchantEvent.order().getStatus()),
                () -> assertSame(refund, merchantEvent.refund()),
                () -> assertEquals(ORDER_NO, afterSaleEvent.orderNo()),
                () -> assertEquals(USER_ID, afterSaleEvent.userId()),
                () -> assertEquals(MERCHANT_ID, afterSaleEvent.merchantId()),
                () -> assertEquals(REFUND_ID, afterSaleEvent.refundId()),
                () -> assertEquals("QUALITY", afterSaleEvent.reasonCode()),
                () -> assertEquals("质量问题", afterSaleEvent.reasonText()));

        InOrder ordered = inOrder(events);
        ordered.verify(events).publishEvent(any(MerchantOrderEvent.class));
        ordered.verify(events).publishEvent(any(AfterSaleSubmittedEvent.class));
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(voucherService, inventoryService, orderItemJson, userCouponMapper);
    }

    @Test
    @DisplayName("退款申请时订单不存在：抛 IllegalStateException 且不发事件")
    void publishRefundAppliedRejectsMissingOrder() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.publishRefundApplied(refundAppliedSnapshot(), refund(), null, null));

        assertEquals("退款申请订单不存在 orderNo=" + ORDER_NO, thrown.getMessage());
        verifyNoInteractions(events);
        verify(orderMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("快照 order 为 null：抛 NullPointerException，不查订单、不发事件")
    void publishRefundAppliedRejectsNullOrder() {
        assertThrows(NullPointerException.class,
                () -> adapter.publishRefundApplied(null, refund(), "QUALITY", "质量问题"));
        verifyNoInteractions(orderMapper, events);
    }

    @Test
    @DisplayName("原因参数为 null：售后事件原样保留 null，不做默认值替换")
    void publishRefundAppliedKeepsNullReason() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO))
                .thenReturn(order(100L, USER_ID, OrderStatuses.PAID));

        adapter.publishRefundApplied(refundAppliedSnapshot(), refund(), null, null);

        AfterSaleSubmittedEvent afterSaleEvent = (AfterSaleSubmittedEvent) captureEvents(2).get(1);
        assertAll(
                () -> assertNull(afterSaleEvent.reasonCode()),
                () -> assertNull(afterSaleEvent.reasonText()));
    }

    @Test
    @DisplayName("两个事件单号来源不同：商家事件取实体，售后事件取快照")
    void publishRefundAppliedUsesDifferentOrderNoSources() {
        Order entity = order(100L, USER_ID, OrderStatuses.PAID);
        entity.setOrderNo("ENTITY");
        OrderSnapshot snapshot = new OrderSnapshot(
                100L, USER_ID, MERCHANT_ID, "SNAP", OrderStatuses.PAID, PAY_AMOUNT, COUPON_ID, PAY_DEADLINE, null);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, "SNAP")).thenReturn(entity);

        adapter.publishRefundApplied(snapshot, refund(), "QUALITY", "质量问题");

        List<Object> published = captureEvents(2);
        assertAll(
                () -> assertEquals("ENTITY", ((MerchantOrderEvent) published.get(0)).orderNo()),
                () -> assertEquals("SNAP", ((AfterSaleSubmittedEvent) published.get(1)).orderNo()));
        verify(orderMapper, times(1)).selectByOrderNoForUpdate(USER_ID, "SNAP");
    }

    @Test
    @DisplayName("退款快照为 null：两个事件都未发布就抛 NullPointerException（不再半发布）")
    void publishRefundAppliedRejectsNullRefundBeforePublishing() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO))
                .thenReturn(order(100L, USER_ID, OrderStatuses.PAID));

        assertThrows(NullPointerException.class,
                () -> adapter.publishRefundApplied(refundAppliedSnapshot(), null, "QUALITY", "质量问题"));

        verifyNoInteractions(events);
    }

    // ------------------------------------------------------------ lockForSettlement

    @Test
    @DisplayName("退款结算：先换分片键再按 user_id + order_no 加锁读")
    void lockForSettlementReturnsSnapshot() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(fullOrder());

        OrderSnapshot snapshot = adapter.lockForSettlement(ORDER_NO);

        assertEquals(fullSnapshot(), snapshot);
        verify(orderUserIndex, times(1)).userIdOf(ORDER_NO);
        verify(orderMapper, times(1)).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("索引查不到分片键：返回 null，不查订单")
    void lockForSettlementReturnsNullWhenIndexMissing() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(null);

        assertNull(adapter.lockForSettlement(ORDER_NO));
        verifyNoInteractions(orderMapper);
    }

    @Test
    @DisplayName("订单行不存在：返回 null")
    void lockForSettlementReturnsNullWhenOrderMissing() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        assertNull(adapter.lockForSettlement(ORDER_NO));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {OrderStatuses.PAID, OrderStatuses.REFUNDED})
    @DisplayName("结算加锁不校验状态：20/80/null 都原样返回，过滤留给 settleUserRefund")
    void lockForSettlementDoesNotFilterStatus(Integer status) {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(100L, USER_ID, status));

        OrderSnapshot snapshot = adapter.lockForSettlement(ORDER_NO);

        assertNotNull(snapshot);
        assertEquals(status, snapshot.status());
    }

    @Test
    @DisplayName("索引异常原样传播，且不会继续查订单")
    void lockForSettlementPropagatesIndexFailure() {
        RuntimeException failure = new RuntimeException("redis down");
        when(orderUserIndex.userIdOf(ORDER_NO)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> adapter.lockForSettlement(ORDER_NO));

        assertSame(failure, thrown);
        verifyNoInteractions(orderMapper);
    }

    // ---------------------------------------------------------- settleUserRefund

    @Test
    @DisplayName("无券订单结算：70→80 命中后回补库存，跳过券回退并发布 REFUND_SETTLED")
    void settleUserRefundCompletesWithoutCoupon() {
        Order order = stubSettlementOrder(null);
        List<OrderItem> items = List.of(item(1L, 2, "50.00"), item(2L, 1, "10.00"));
        when(orderItemJson.resolve(order)).thenReturn(items);
        RefundSnapshot refund = refund();

        adapter.settleUserRefund(refund, INVENTORY_REASON);

        LambdaUpdateWrapper<Order> wrapper = captureUpdateWrapper();
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();

        MerchantOrderEvent event = captureMerchantOrderEvent();
        assertAll(
                () -> assertEquals(MerchantOrderEvent.Type.REFUND_SETTLED, event.type()),
                () -> assertEquals(ORDER_NO, event.orderNo()),
                () -> assertSame(order, event.order()),
                () -> assertEquals(OrderStatuses.REFUNDED, event.order().getStatus()),
                () -> assertSame(refund, event.refund()),
                () -> assertTrue(hasExactCondition(where, "user_id")),
                () -> assertTrue(hasExactCondition(where, "id"), "WHERE 必须按独立主键 id 定位，不能被 user_id 命中"),
                () -> assertTrue(where.contains("status")),
                () -> assertTrue(set.contains("status"), "SET 必须写入目标状态"),
                () -> assertEquals(4, params.size(), "WHERE 7/100/70 与 SET 80 共四个绑定值"),
                () -> assertTrue(params.containsValue(USER_ID)),
                () -> assertTrue(params.containsValue(100L)),
                () -> assertTrue(params.containsValue(OrderStatuses.REFUNDING), "WHERE 必须限定 70"),
                () -> assertTrue(params.containsValue(OrderStatuses.REFUNDED), "SET 必须写 80"));

        InOrder ordered = inOrder(orderMapper, inventoryService, events);
        ordered.verify(orderMapper).update(isNull(), any());
        ordered.verify(inventoryService).releaseAfterCommit(eq(ORDER_NO), same(items), eq(INVENTORY_REASON));
        ordered.verify(events).publishEvent(any(Object.class));
        verify(userCouponMapper, never()).releaseAfterRefund(anyString(), any());
    }

    @Test
    @DisplayName("有券订单结算：按 orderNo + userId 回退券且必须命中一行")
    void settleUserRefundReleasesCoupon() {
        Order order = stubSettlementOrder(COUPON_ID);
        when(userCouponMapper.releaseAfterRefund(ORDER_NO, USER_ID)).thenReturn(1);

        adapter.settleUserRefund(refund(), INVENTORY_REASON);

        verify(userCouponMapper, times(1)).releaseAfterRefund(ORDER_NO, USER_ID);
        InOrder ordered = inOrder(inventoryService, userCouponMapper);
        ordered.verify(inventoryService).releaseAfterCommit(eq(ORDER_NO), anyList(), eq(INVENTORY_REASON));
        ordered.verify(userCouponMapper).releaseAfterRefund(ORDER_NO, USER_ID);
        assertEquals(MerchantOrderEvent.Type.REFUND_SETTLED, captureMerchantOrderEvent().type());
    }

    @Test
    @DisplayName("索引查不到用户：抛“退款订单不存在”，后续协作者全不执行")
    void settleUserRefundRejectsUnknownOrderIndex() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(null);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("退款订单不存在 orderNo=" + ORDER_NO, thrown.getMessage());
        verifyNoInteractions(orderMapper, inventoryService, orderItemJson, userCouponMapper, events);
    }

    @Test
    @DisplayName("订单行不存在：抛同样的“退款订单不存在”，不更新状态")
    void settleUserRefundRejectsMissingOrder() {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("退款订单不存在 orderNo=" + ORDER_NO, thrown.getMessage());
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(inventoryService, userCouponMapper, events);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {OrderStatuses.PAID, OrderStatuses.REFUNDED})
    @DisplayName("订单不在退款中：抛 IllegalStateException，库存/券/事件都不碰")
    void settleUserRefundRejectsNonRefundingOrder(Integer status) {
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(100L, USER_ID, status));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("订单不在退款中，不能结算 orderNo=" + ORDER_NO + " status=" + status, thrown.getMessage());
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(inventoryService, orderItemJson, userCouponMapper, events);
    }

    @Test
    @DisplayName("订单状态更新 0 行：抛“订单状态变更失败”，库存/券/事件都不碰")
    void settleUserRefundRejectsFailedStatusUpdate() {
        stubSettlementOrder(null);
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("订单状态变更失败 orderNo=" + ORDER_NO + " rows=0", thrown.getMessage());
        verifyNoInteractions(inventoryService, orderItemJson, userCouponMapper, events);
    }

    @Test
    @DisplayName("券回退 0 行：直接抛“优惠券回退失败”，不尽力而为，也不发事件")
    void settleUserRefundRejectsFailedCouponRelease() {
        stubSettlementOrder(COUPON_ID);
        when(userCouponMapper.releaseAfterRefund(ORDER_NO, USER_ID)).thenReturn(0);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("优惠券回退失败 orderNo=" + ORDER_NO + " couponId=" + COUPON_ID + " rows=0",
                thrown.getMessage());
        verify(inventoryService, times(1)).releaseAfterCommit(eq(ORDER_NO), anyList(), eq(INVENTORY_REASON));
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("订单状态更新 2 行：同样视为失败，异常消息带 rows=2，库存/券/事件都不碰")
    void settleUserRefundRejectsMultipleUpdatedRows() {
        stubSettlementOrder(null);
        when(orderMapper.update(isNull(), any())).thenReturn(2);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("订单状态变更失败 orderNo=" + ORDER_NO + " rows=2", thrown.getMessage());
        verifyNoInteractions(inventoryService, orderItemJson, userCouponMapper, events);
    }

    @Test
    @DisplayName("券回退 2 行：异常消息带 rows=2，不发事件")
    void settleUserRefundRejectsMultipleCouponRows() {
        stubSettlementOrder(COUPON_ID);
        when(userCouponMapper.releaseAfterRefund(ORDER_NO, USER_ID)).thenReturn(2);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertEquals("优惠券回退失败 orderNo=" + ORDER_NO + " couponId=" + COUPON_ID + " rows=2",
                thrown.getMessage());
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("S7：索引/订单缺失/状态不符的异常单号取 refund.orderNo()，不是实体单号")
    void settleUserRefundEarlyFailuresUseRefundOrderNo() {
        RefundSnapshot refund = new RefundSnapshot(
                REFUND_ID, "REFUND_NO", 5, "质量问题", PAY_AMOUNT, PAID_AT, null, null);

        when(orderUserIndex.userIdOf("REFUND_NO")).thenReturn(null);
        String indexMissing = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund, INVENTORY_REASON)).getMessage();

        when(orderUserIndex.userIdOf("REFUND_NO")).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, "REFUND_NO")).thenReturn(null);
        String orderMissing = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund, INVENTORY_REASON)).getMessage();

        Order entity = order(100L, USER_ID, OrderStatuses.PAID);
        entity.setOrderNo("ENTITY_NO");
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, "REFUND_NO")).thenReturn(entity);
        String notRefunding = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund, INVENTORY_REASON)).getMessage();

        assertAll(
                () -> assertEquals("退款订单不存在 orderNo=REFUND_NO", indexMissing),
                () -> assertEquals("退款订单不存在 orderNo=REFUND_NO", orderMissing),
                () -> assertEquals("订单不在退款中，不能结算 orderNo=REFUND_NO status=20", notRefunding));
    }

    @Test
    @DisplayName("S7：订单更新/券回退失败的异常单号取实体 orderNo，不用 refund.orderNo()")
    void settleUserRefundLateFailuresUseEntityOrderNo() {
        RefundSnapshot refund = new RefundSnapshot(
                REFUND_ID, "REFUND_NO", 5, "质量问题", PAY_AMOUNT, PAID_AT, null, null);
        Order entity = order(100L, USER_ID, OrderStatuses.REFUNDING);
        entity.setOrderNo("ENTITY_NO");
        entity.setUserCouponId(COUPON_ID);
        when(orderUserIndex.userIdOf("REFUND_NO")).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, "REFUND_NO")).thenReturn(entity);
        when(orderItemJson.resolve(entity)).thenReturn(List.of());
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        String updateFailure = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund, INVENTORY_REASON)).getMessage();

        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(userCouponMapper.releaseAfterRefund("ENTITY_NO", USER_ID)).thenReturn(0);
        String couponFailure = assertThrows(IllegalStateException.class,
                () -> adapter.settleUserRefund(refund, INVENTORY_REASON)).getMessage();

        assertAll(
                () -> assertEquals("订单状态变更失败 orderNo=ENTITY_NO rows=0", updateFailure),
                () -> assertEquals("优惠券回退失败 orderNo=ENTITY_NO couponId=500 rows=0", couponFailure));
    }

    @Test
    @DisplayName("库存回补抛异常：原样抛出，券回退与事件都不执行")
    void settleUserRefundPropagatesInventoryFailure() {
        stubSettlementOrder(null);
        RuntimeException failure = new RuntimeException("inventory down");
        doThrow(failure).when(inventoryService).releaseAfterCommit(eq(ORDER_NO), anyList(), eq(INVENTORY_REASON));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> adapter.settleUserRefund(refund(), INVENTORY_REASON));

        assertSame(failure, thrown);
        verify(userCouponMapper, never()).releaseAfterRefund(anyString(), any());
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("库存明细为空、原因为 null：仍调用一次库存回补，原样传递")
    void settleUserRefundPassesEmptyItemsAndNullReason() {
        Order order = stubSettlementOrder(null);
        List<OrderItem> empty = List.of();
        when(orderItemJson.resolve(order)).thenReturn(empty);

        adapter.settleUserRefund(refund(), null);

        verify(inventoryService, times(1)).releaseAfterCommit(eq(ORDER_NO), same(empty), isNull());
        assertEquals(MerchantOrderEvent.Type.REFUND_SETTLED, captureMerchantOrderEvent().type());
    }

    @Test
    @DisplayName("退款快照为 null：抛 NullPointerException，无任何协作者交互")
    void settleUserRefundRejectsNullRefund() {
        assertThrows(NullPointerException.class, () -> adapter.settleUserRefund(null, INVENTORY_REASON));
        verifyNoInteractions(orderUserIndex, orderMapper, inventoryService, orderItemJson, userCouponMapper, events);
    }

    // ------------------------------------------------------- publishRefundSettled

    @Test
    @DisplayName("系统退款：只发退款字段事件，订单引用为 null 且不碰订单表")
    void publishRefundSettledPublishesRefundOnlyEvent() {
        RefundSnapshot refund = refund();

        adapter.publishRefundSettled(ORDER_NO, refund);

        MerchantOrderEvent event = captureMerchantOrderEvent();
        assertAll(
                () -> assertEquals(MerchantOrderEvent.Type.REFUND_SETTLED, event.type()),
                () -> assertEquals(ORDER_NO, event.orderNo()),
                () -> assertNull(event.order()),
                () -> assertSame(refund, event.refund()));
        verifyNoInteractions(orderMapper, orderUserIndex, inventoryService, userCouponMapper);
    }

    @Test
    @DisplayName("事件单号以形参 orderNo 为准，退款单号只做兜底")
    void publishRefundSettledUsesOrderNoParameter() {
        RefundSnapshot refund = refund();

        adapter.publishRefundSettled("OTHER", refund);

        assertEquals("OTHER", captureMerchantOrderEvent().orderNo());
    }

    @Test
    @DisplayName("形参 orderNo 为空：回落到 refund.orderNo()")
    void publishRefundSettledFallsBackToRefundOrderNo() {
        adapter.publishRefundSettled(null, refund());

        assertEquals(ORDER_NO, captureMerchantOrderEvent().orderNo());
    }

    @Test
    @DisplayName("退款快照为 null：事件工厂抛 NullPointerException，零事件")
    void publishRefundSettledRejectsNullRefund() {
        assertThrows(NullPointerException.class, () -> adapter.publishRefundSettled(ORDER_NO, null));
        verifyNoInteractions(events);
    }

    // ------------------------------------------------------------------- helpers

    private Order waitPayOrder() {
        Order order = order(100L, USER_ID, OrderStatuses.WAIT_PAY);
        order.setUserCouponId(COUPON_ID);
        return order;
    }

    private void stubSuccessfulPayment(Order order) {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);
        when(voucherService.reserve(order)).thenReturn(VOUCHER_CODE);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(userCouponMapper.markUsed(ORDER_NO, USER_ID)).thenReturn(1);
    }

    private Order stubSettlementOrder(Long couponId) {
        Order order = order(100L, USER_ID, OrderStatuses.REFUNDING);
        order.setUserCouponId(couponId);
        when(orderUserIndex.userIdOf(ORDER_NO)).thenReturn(USER_ID);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemJson.resolve(order)).thenReturn(List.of(item(1L, 1, "100.00")));
        return order;
    }

    private List<Object> captureEvents(int expectedCount) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(expectedCount)).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    private MerchantOrderEvent captureMerchantOrderEvent() {
        return (MerchantOrderEvent) captureEvents(1).get(0);
    }

    private static AbstractWrapper<Order, ?, ?> detailOf(Wrapper<Order> wrapper) {
        return (AbstractWrapper<Order, ?, ?>) wrapper;
    }

    /**
     * 捕获条件更新使用的 {@link LambdaUpdateWrapper}，供断言 WHERE 条件、SET 赋值与绑定参数。
     * 每个用例只允许一次 update，因此这里同时校验调用次数。
     */
    private LambdaUpdateWrapper<Order> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<Order>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper, times(1)).update(isNull(), captor.capture());
        return (LambdaUpdateWrapper<Order>) captor.getValue();
    }

    /**
     * 断言 WHERE 中存在独立的列条件（如 {@code id = ...}），避免被 {@code user_id} 的子串误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=").matcher(where).find();
    }

    private static Order order(long id, Long userId, Integer status) {
        Order order = new Order();
        order.setId(id);
        order.setOrderNo(ORDER_NO);
        order.setUserId(userId);
        order.setMerchantId(MERCHANT_ID);
        order.setStatus(status);
        order.setPayAmount(PAY_AMOUNT);
        order.setPayDeadline(PAY_DEADLINE);
        return order;
    }

    private static Order fullOrder() {
        Order order = order(100L, USER_ID, OrderStatuses.PAID);
        order.setUserCouponId(COUPON_ID);
        order.setPaidAt(PAID_AT);
        return order;
    }

    private static OrderSnapshot fullSnapshot() {
        return new OrderSnapshot(100L, USER_ID, MERCHANT_ID, ORDER_NO, OrderStatuses.PAID, PAY_AMOUNT, COUPON_ID,
                PAY_DEADLINE, PAID_AT);
    }

    private static OrderSnapshot paySnapshot() {
        return new OrderSnapshot(100L, USER_ID, MERCHANT_ID, ORDER_NO, OrderStatuses.WAIT_PAY, PAY_AMOUNT, COUPON_ID,
                PAY_DEADLINE, null);
    }

    private static OrderSnapshot refundingSnapshot() {
        return new OrderSnapshot(100L, USER_ID, MERCHANT_ID, ORDER_NO, OrderStatuses.PAID, PAY_AMOUNT, COUPON_ID,
                PAY_DEADLINE, null);
    }

    private static OrderSnapshot refundAppliedSnapshot() {
        return new OrderSnapshot(100L, USER_ID, MERCHANT_ID, ORDER_NO, OrderStatuses.PAID, PAY_AMOUNT, COUPON_ID,
                PAY_DEADLINE, null);
    }

    private static RefundSnapshot refund() {
        return new RefundSnapshot(REFUND_ID, ORDER_NO, 5, "质量问题", PAY_AMOUNT, PAID_AT, null, null);
    }

    private static OrderItem item(long productId, int quantity, String amount) {
        return new OrderItem(productId, "商品" + productId, new BigDecimal(amount), quantity, new BigDecimal(amount));
    }
}
