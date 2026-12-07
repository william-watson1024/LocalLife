package com.locallife.order;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.job.OrderTimeoutJob;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mq.OrderTimeoutListener;
import com.locallife.order.service.OrderCreateCommand;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService;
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
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 超时关单：业务侧（不依赖 broker）+ 兜底扫描。
 * <p>
 * 重点仍然是「重跑不会多退」：定时任务和 MQ 消息两条路径都会反复打到同一张单，
 * 库存回补只能发生一次。
 */
@SpringBootTest
class OrderTimeoutCloseTest {

    @Autowired OrderService orderService;
    @Autowired OrderCreateService orderCreateService;
    @Autowired OrderTimeoutJob job;
    @Autowired OrderTimeoutListener listener;
    @Autowired OrderMapper orderMapper;
    @Autowired ProductMapper productMapper;
    @Autowired UserCouponMapper userCouponMapper;

    private final List<Long> users = new ArrayList<>();
    private final List<Long> products = new ArrayList<>();
    private final List<Long> coupons = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long userId : users) {
            orderMapper.delete(new LambdaQueryWrapper<Order>().eq(Order::getUserId, userId));
        }
        for (Long id : coupons) userCouponMapper.deleteById(id);
        for (Long id : products) productMapper.deleteById(id);
        users.clear();
        products.clear();
        coupons.clear();
    }

    private long newUser() {
        long id = 71_000_000L + ThreadLocalRandom.current().nextInt(1_000_000);
        users.add(id);
        return id;
    }

    private Product newProduct(int stock) {
        Product p = new Product();
        p.setMerchantId(1L);
        p.setTitle("超时关单测试套餐");
        p.setDescription("");
        p.setOriginalPrice(new BigDecimal("120.00"));
        p.setSalePrice(new BigDecimal("100.00"));
        p.setStock(stock);
        p.setSoldCount(0);
        p.setStatus(1);
        productMapper.insert(p);
        products.add(p.getId());
        return p;
    }

    private UserCoupon newCoupon(long userId) {
        UserCoupon c = new UserCoupon();
        c.setUserId(userId);
        c.setTemplateId(ThreadLocalRandom.current().nextLong(1_000_000));
        c.setMerchantId(1L);
        c.setThresholdAmount(new BigDecimal("0.00"));
        c.setDiscountAmount(new BigDecimal("20.00"));
        c.setStatus(0);
        c.setExpireAt(LocalDateTime.now().plusDays(7));
        userCouponMapper.insert(c);
        coupons.add(c.getId());
        return c;
    }

    /** 把截止时间改到 secondsAgo 秒之前，模拟已经超时 */
    private void expire(Order order, long secondsAgo) {
        LocalDateTime deadline = LocalDateTime.now().minusSeconds(secondsAgo);
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getPayDeadline, deadline));
        order.setPayDeadline(deadline);
    }

    private int stockOf(Long productId) {
        return productMapper.selectById(productId).getStock();
    }

    private int statusOf(Order order) {
        return orderMapper.selectById(order.getId()).getStatus();
    }

    private Order createOrder(long userId, Long productId, int quantity, Long couponId) {
        OrderService.Quote quote = orderService.quote(userId, productId, quantity, couponId);
        OrderService.AmountSnapshot expected = new OrderService.AmountSnapshot(
                quote.originalAmount(), quote.discountAmount(), quote.payAmount());
        return orderCreateService.create(new OrderCreateCommand(userId, productId, quantity, couponId,
                UUID.randomUUID().toString(), expected));
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("超时关单：状态 40、库存回补、券释放")
    void closeReleasesStockAndCoupon() {
        long userId = newUser();
        Product p = newProduct(10);
        UserCoupon c = newCoupon(userId);
        Order order = createOrder(userId, p.getId(), 2, c.getId());
        assertEquals(8, stockOf(p.getId()));

        expire(order, 60);
        assertTrue(orderService.closeExpired(order), "应当真正关掉");

        Order closed = orderMapper.selectById(order.getId());
        assertEquals(Order.TIMEOUT_CLOSED, closed.getStatus().intValue());
        assertNotNull(closed.getClosedAt(), "要记下关闭时间");
        assertEquals(10, stockOf(p.getId()), "库存要按订单数量回补");

        UserCoupon released = userCouponMapper.selectById(c.getId());
        assertEquals(0, released.getStatus().intValue(), "券要释放");
        assertNull(released.getOrderNo());
    }

    @Test
    @DisplayName("超时关单：重复执行不会多退库存")
    void secondCloseIsNoop() {
        long userId = newUser();
        Product p = newProduct(10);
        Order order = createOrder(userId, p.getId(), 2, null);
        expire(order, 60);

        assertTrue(orderService.closeExpired(order));
        assertFalse(orderService.closeExpired(order), "第二次必须什么都不做");
        assertEquals(10, stockOf(p.getId()), "库存只能回补一次");
        assertEquals(0, productMapper.selectById(p.getId()).getSoldCount().intValue());
    }

    @Test
    @DisplayName("已支付的订单不会被关掉")
    void paidOrderIsNotClosed() {
        long userId = newUser();
        Product p = newProduct(10);
        Order order = createOrder(userId, p.getId(), 1, null);
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getStatus, Order.PAID));
        expire(order, 60);

        assertFalse(orderService.closeExpired(order));
        assertEquals(9, stockOf(p.getId()), "已支付的单不能被回补库存");
        assertEquals(Order.PAID, statusOf(order));
    }

    @Test
    @DisplayName("兜底扫描：宽限期内的过期单捞不到，超出的才捞得到")
    void scanRespectsGrace() {
        long userId = newUser();
        Product p = newProduct(10);
        Order order = createOrder(userId, p.getId(), 1, null);

        expire(order, 60);   // 过期 1 分钟
        assertFalse(containsOrder(orderService.findExpiredBefore(LocalDateTime.now().minusMinutes(5), 500),
                order.getOrderNo()), "宽限期 5 分钟内的不该被扫到");

        expire(order, 600);  // 过期 10 分钟
        assertTrue(containsOrder(orderService.findExpiredBefore(LocalDateTime.now().minusMinutes(5), 500),
                order.getOrderNo()), "超过宽限期就该被扫到");
    }

    @Test
    @DisplayName("兜底任务：一轮把过期单全部关掉")
    void jobClosesExpiredOrders() {
        long userId = newUser();
        Product p = newProduct(10);
        Order a = createOrder(userId, p.getId(), 1, null);
        Order b = createOrder(userId, p.getId(), 1, null);
        expire(a, 600);
        expire(b, 600);

        int closed = job.runOnce();

        assertTrue(closed >= 2, "至少把这两张关掉，实际 " + closed);
        assertEquals(Order.TIMEOUT_CLOSED, statusOf(a));
        assertEquals(Order.TIMEOUT_CLOSED, statusOf(b));
        assertEquals(10, stockOf(p.getId()), "两张都回补");
    }

    @Test
    @DisplayName("消费者：已超时的消息会把订单关掉；陌生订单号不炸")
    void listenerClosesExpiredOrder() {
        long userId = newUser();
        Product p = newProduct(10);
        Order order = createOrder(userId, p.getId(), 1, null);
        expire(order, 60);

        listener.onMessage(order.getOrderNo());

        assertEquals(Order.TIMEOUT_CLOSED, statusOf(order));
        assertEquals(10, stockOf(p.getId()));

        assertDoesNotThrow(() -> listener.onMessage("NOT-EXIST-" + System.nanoTime()));
        assertDoesNotThrow(() -> listener.onMessage(" "));
    }

    private boolean containsOrder(List<Order> orders, String orderNo) {
        return orders.stream().anyMatch(o -> orderNo.equals(o.getOrderNo()));
    }
}
