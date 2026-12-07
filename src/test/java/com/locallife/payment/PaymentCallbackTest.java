package com.locallife.payment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.OrderCreateCommand;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService;
import com.locallife.order.service.OrderService.AmountSnapshot;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import com.locallife.payment.service.PaymentCallbackService;
import com.locallife.payment.service.PaymentService;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 支付回调：入账、幂等、以及「钱到了但单不能收货」的分支。
 * <p>
 * 全部走真实的 {@link PaymentCallbackService#handle}（含验签），不绕过入口。
 */
@SpringBootTest
class PaymentCallbackTest {

    @Autowired PaymentCallbackService callbackService;
    @Autowired PaymentService paymentService;
    @Autowired MockPaymentGateway gateway;
    @Autowired OrderCreateService orderCreateService;
    @Autowired OrderService orderService;
    @Autowired OrderMapper orderMapper;
    @Autowired ProductMapper productMapper;
    @Autowired PaymentRecordMapper recordMapper;
    @Autowired PaymentRefundMapper refundMapper;

    private final List<Long> users = new ArrayList<>();
    private final List<Long> products = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long userId : users) {
            List<Order> orders = orderMapper.selectList(
                    new LambdaQueryWrapper<Order>().eq(Order::getUserId, userId));
            for (Order o : orders) {
                recordMapper.delete(new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderNo, o.getOrderNo()));
                refundMapper.delete(new LambdaQueryWrapper<PaymentRefund>()
                        .eq(PaymentRefund::getOrderNo, o.getOrderNo()));
                orderMapper.deleteById(o.getId());
            }
        }
        for (Long id : products) productMapper.deleteById(id);
        users.clear();
        products.clear();
    }

    private long newUser() {
        long id = 72_000_000L + ThreadLocalRandom.current().nextInt(1_000_000);
        users.add(id);
        return id;
    }

    private Order newOrder(long userId) {
        Product p = new Product();
        p.setMerchantId(1L);
        p.setTitle("支付测试套餐");
        p.setDescription("");
        p.setOriginalPrice(new BigDecimal("120.00"));
        p.setSalePrice(new BigDecimal("100.00"));
        p.setStock(10);
        p.setSoldCount(0);
        p.setStatus(1);
        productMapper.insert(p);
        products.add(p.getId());
        AmountSnapshot expected = new AmountSnapshot(p.getSalePrice(), BigDecimal.ZERO, p.getSalePrice());
        return orderCreateService.create(new OrderCreateCommand(userId, p.getId(), 1, null,
                UUID.randomUUID().toString(), expected));
    }

    private boolean deliver(Order order, String tradeNo) {
        MockPaymentGateway.SignedCallback cb = gateway.buildCallback(paymentOrder(order), tradeNo);
        return callbackService.handle(MockPaymentGateway.CHANNEL, cb.body(), cb.headers());
    }

    private int statusOf(Order order) {
        return orderMapper.selectById(order.getId()).getStatus();
    }

    private long recordCount(String orderNo) {
        return recordMapper.selectCount(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOrderNo, orderNo));
    }

    private List<PaymentRefund> refundsOf(String orderNo) {
        return refundMapper.selectList(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo));
    }

    private Map<String, String> sign(String body) {
        long ts = System.currentTimeMillis();
        return Map.of(MockPaymentGateway.HEADER_TIMESTAMP, String.valueOf(ts),
                MockPaymentGateway.HEADER_SIGNATURE, gateway.sign(body, ts));
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("正常回调：订单转已支付，记一条流水")
    void normalCallbackPaysOrder() {
        long userId = newUser();
        Order order = newOrder(userId);

        assertTrue(deliver(order, "MOCK-A"));

        Order paid = orderMapper.selectById(order.getId());
        assertEquals(Order.PAID, paid.getStatus().intValue());
        assertNotNull(paid.getPaidAt(), "要记下支付时间");
        assertEquals(1, recordCount(order.getOrderNo()));
        assertEquals(PaymentRecord.STATUS_OK,
                recordMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderNo, order.getOrderNo())).get(0).getStatus().intValue());
        assertTrue(refundsOf(order.getOrderNo()).isEmpty());
    }

    @Test
    @DisplayName("重复通知：只记一条流水")
    void duplicateCallbackIsIdempotent() {
        long userId = newUser();
        Order order = newOrder(userId);

        assertTrue(deliver(order, "MOCK-A"));
        assertTrue(deliver(order, "MOCK-A"));

        assertEquals(1, recordCount(order.getOrderNo()));
        assertEquals(Order.PAID, statusOf(order));
        assertTrue(refundsOf(order.getOrderNo()).isEmpty(), "重复通知不能产生退款单");
    }

    @Test
    @DisplayName("同一订单来了两笔不同流水：第二笔进待退款")
    void secondTradeNoCreatesRefund() {
        long userId = newUser();
        Order order = newOrder(userId);

        assertTrue(deliver(order, "MOCK-A"));
        assertTrue(deliver(order, "MOCK-B"));

        assertEquals(2, recordCount(order.getOrderNo()));
        assertEquals(Order.PAID, statusOf(order), "订单仍然是已支付");
        List<PaymentRefund> refunds = refundsOf(order.getOrderNo());
        assertEquals(1, refunds.size());
        assertEquals(PaymentRefund.REASON_DUPLICATE_PAY, refunds.get(0).getReason());
        assertEquals(PaymentRefund.WAIT, refunds.get(0).getStatus().intValue());
    }

    @Test
    @DisplayName("关单后到账：订单保持已超时，生成退款单")
    void callbackAfterTimeoutCreatesRefund() {
        long userId = newUser();
        Order order = newOrder(userId);

        LocalDateTime deadline = LocalDateTime.now().minusSeconds(60);
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getPayDeadline, deadline));
        Order reloaded = orderMapper.selectById(order.getId());
        assertTrue(orderService.closeExpired(reloaded));
        assertEquals(Order.TIMEOUT_CLOSED, statusOf(order));

        assertTrue(deliver(order, "MOCK-LATE"));

        assertEquals(Order.TIMEOUT_CLOSED, statusOf(order), "不能把已超时的单改回已支付");
        List<PaymentRefund> refunds = refundsOf(order.getOrderNo());
        assertEquals(1, refunds.size());
        assertEquals(PaymentRefund.REASON_ORDER_CLOSED, refunds.get(0).getReason());
    }

    @Test
    @DisplayName("取消后到账：订单保持已取消，生成退款单")
    void callbackAfterCancelCreatesRefund() {
        long userId = newUser();
        Order order = newOrder(userId);
        orderService.cancel(userId, order.getOrderNo());
        assertEquals(Order.CANCELLED, statusOf(order));

        assertTrue(deliver(order, "MOCK-LATE"));

        assertEquals(Order.CANCELLED, statusOf(order));
        assertEquals(1, refundsOf(order.getOrderNo()).size());
    }

    @Test
    @DisplayName("金额不符：订单不动，流水标异常")
    void amountMismatchDoesNotPay() {
        long userId = newUser();
        Order order = newOrder(userId);

        String body = "{\"orderNo\":\"" + order.getOrderNo() + "\",\"channelTradeNo\":\"MOCK-BAD\","
                + "\"amount\":\"0.01\",\"paidAt\":\"" + LocalDateTime.now() + "\"}";
        assertTrue(callbackService.handle(MockPaymentGateway.CHANNEL, body, sign(body)));

        assertEquals(Order.WAIT_PAY, statusOf(order), "金额不对不能改订单");
        List<PaymentRecord> records = recordMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOrderNo, order.getOrderNo()));
        assertEquals(1, records.size());
        assertEquals(PaymentRecord.STATUS_ABNORMAL, records.get(0).getStatus().intValue());
        assertTrue(refundsOf(order.getOrderNo()).isEmpty());
    }

    @Test
    @DisplayName("验签失败：什么都不写，且返回失败让渠道重试")
    void badSignatureIsRejected() {
        long userId = newUser();
        Order order = newOrder(userId);

        MockPaymentGateway.SignedCallback cb = gateway.buildCallback(paymentOrder(order));
        Map<String, String> forged = Map.of(
                MockPaymentGateway.HEADER_TIMESTAMP, String.valueOf(System.currentTimeMillis()),
                MockPaymentGateway.HEADER_SIGNATURE, "deadbeef");

        assertFalse(callbackService.handle(MockPaymentGateway.CHANNEL, cb.body(), forged));
        assertEquals(Order.WAIT_PAY, statusOf(order));
        assertEquals(0, recordCount(order.getOrderNo()));
    }

    @Test
    @DisplayName("时间戳过期：按重放处理")
    void staleTimestampIsRejected() {
        long userId = newUser();
        Order order = newOrder(userId);

        MockPaymentGateway.SignedCallback cb = gateway.buildCallback(paymentOrder(order));
        long old = System.currentTimeMillis() - 3600_000L;
        Map<String, String> stale = Map.of(
                MockPaymentGateway.HEADER_TIMESTAMP, String.valueOf(old),
                MockPaymentGateway.HEADER_SIGNATURE, gateway.sign(cb.body(), old));

        assertFalse(callbackService.handle(MockPaymentGateway.CHANNEL, cb.body(), stale));
        assertEquals(0, recordCount(order.getOrderNo()));
    }

    @Test
    @DisplayName("订单不存在：不抛异常，返回成功让它别再重试")
    void unknownOrderIsAccepted() {
        String body = "{\"orderNo\":\"NOT-EXIST-" + System.nanoTime() + "\",\"channelTradeNo\":\"MOCK-X\","
                + "\"amount\":\"1.00\",\"paidAt\":\"" + LocalDateTime.now() + "\"}";
        assertTrue(callbackService.handle(MockPaymentGateway.CHANNEL, body, sign(body)));
    }

    @Test
    @DisplayName("并发同一笔回调：只记一条流水")
    void concurrentCallbacksRecordOnce() throws Exception {
        long userId = newUser();
        Order order = newOrder(userId);
        MockPaymentGateway.SignedCallback cb = gateway.buildCallback(paymentOrder(order), "MOCK-SAME");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                if (callbackService.handle(MockPaymentGateway.CHANNEL, cb.body(), cb.headers())) {
                    accepted.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, recordCount(order.getOrderNo()), "同一笔流水只能记一次");
        assertEquals(Order.PAID, statusOf(order));
        assertTrue(refundsOf(order.getOrderNo()).isEmpty());
    }

    @Test
    @DisplayName("mock 收银台确认：走完整链路，订单变已支付")
    void mockConfirmPaysOrder() {
        long userId = newUser();
        Order order = newOrder(userId);

        assertTrue(paymentService.mockConfirm(userId, order.getOrderNo()));
        assertEquals(Order.PAID, statusOf(order));
        assertEquals(1, recordCount(order.getOrderNo()));
    }

    @Test
    @DisplayName("发起支付的三个闸门")
    void prepayGuards() {
        long owner = newUser();
        long other = newUser();
        Order order = newOrder(owner);

        assertThrows(BizException.class, () -> paymentService.prepay(other, order.getOrderNo()),
                "别人的订单不能付");
        assertNotNull(paymentService.prepay(owner, order.getOrderNo()).payUrl());

        deliver(order, "MOCK-PAY");
        assertThrows(BizException.class, () -> paymentService.prepay(owner, order.getOrderNo()),
                "已支付的订单不能再发起支付");

        Order expired = newOrder(owner);
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, expired.getId())
                .set(Order::getPayDeadline, LocalDateTime.now().minusSeconds(1)));
        assertThrows(BizException.class, () -> paymentService.prepay(owner, expired.getOrderNo()),
                "已超时的订单不能再发起支付");
    }

    private static PaymentOrder paymentOrder(Order order) {
        return new PaymentOrder(order.getOrderNo(), order.getUserId(),
                order.getPayAmount(), order.getPayDeadline());
    }
}
