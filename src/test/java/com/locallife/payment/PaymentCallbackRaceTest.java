package com.locallife.payment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.OrderCreateCommand;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService.AmountSnapshot;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import com.locallife.payment.service.PaymentCallbackService;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 支付回调与关单并发时的正确性。
 * <p>
 * 场景：回调开始时订单还是待支付，回调进行中另一个事务把它关掉了。
 * 期望：回调最终必须留下一条退款单——否则就是「钱收了、单关了、库存退了、没有任何退款记录」。
 * <p>
 * 用「另一个事务先锁住订单行、再提交」的方式把交错点钉死，不靠 sleep 撞运气
 * （sleep 只是用来让被测线程一定卡在锁上）。
 */
@SpringBootTest
class PaymentCallbackRaceTest {

    @Autowired PaymentCallbackService callbackService;
    @Autowired MockPaymentGateway gateway;
    @Autowired OrderCreateService orderCreateService;
    @Autowired OrderMapper orderMapper;
    @Autowired ProductMapper productMapper;
    @Autowired PaymentRecordMapper recordMapper;
    @Autowired PaymentRefundMapper refundMapper;
    @Autowired PlatformTransactionManager txManager;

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

    private Order newOrder() {
        long userId = 73_000_000L + ThreadLocalRandom.current().nextInt(1_000_000);
        users.add(userId);

        Product p = new Product();
        p.setMerchantId(1L);
        p.setTitle("并发测试套餐");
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

    private long recordCount(String orderNo) {
        return recordMapper.selectCount(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOrderNo, orderNo));
    }

    private long refundCount(String orderNo) {
        return refundMapper.selectCount(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo));
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("回调进行中订单被关掉：必须留下退款单")
    void refundMustExistWhenOrderClosesMidCallback() throws Exception {
        Order order = newOrder();
        MockPaymentGateway.SignedCallback callback =
                gateway.buildCallback(new PaymentOrder(order.getOrderNo(), order.getUserId(),
                        order.getPayAmount(), order.getPayDeadline()), "MOCK-RACE-" + System.nanoTime());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch orderChanged = new CountDownLatch(1);

        // 另一个事务：把订单关掉，拿着行锁不放，直到回调已经卡在锁上
        Future<?> closer = pool.submit(() -> new TransactionTemplate(txManager).execute(status -> {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .set(Order::getStatus, Order.TIMEOUT_CLOSED)
                    .set(Order::getClosedAt, LocalDateTime.now()));
            orderChanged.countDown();
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));

        assertTrue(orderChanged.await(10, TimeUnit.SECONDS), "关单事务没起来");

        boolean accepted = callbackService.handle(
                MockPaymentGateway.CHANNEL, callback.body(), callback.headers());
        closer.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        assertTrue(accepted, "回调应答成功");
        assertEquals(1, recordCount(order.getOrderNo()), "钱要记进流水");
        assertEquals(1, refundCount(order.getOrderNo()),
                "订单已经关闭，必须留下退款单，否则这笔钱没人管");
        assertEquals(Order.TIMEOUT_CLOSED, orderMapper.selectById(order.getId()).getStatus().intValue());
    }
}
