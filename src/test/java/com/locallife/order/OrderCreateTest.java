package com.locallife.order;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 下单链路的正确性。
 * <p>
 * 重点不是「能下成功」，而是失败时**什么都不留下**：
 * 库存已经扣了、券已经锁了，结果订单没建成——那才是最贵的一类 bug。
 * 所以每条失败用例都断言库存和券回到了原样。
 */
@SpringBootTest
class OrderCreateTest {

    @Autowired OrderService orderService;
    @Autowired OrderCreateService orderCreateService;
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
        long id;
        do {
            id = 70_000_000L + ThreadLocalRandom.current().nextInt(1_000_000);
        } while (users.contains(id));
        users.add(id);
        return id;
    }

    private Product newProduct(long merchantId, String salePrice, int stock) {
        Product p = new Product();
        p.setMerchantId(merchantId);
        p.setTitle("测试套餐");
        p.setDescription("");
        p.setOriginalPrice(new BigDecimal(salePrice).add(new BigDecimal("20.00")));
        p.setSalePrice(new BigDecimal(salePrice));
        p.setStock(stock);
        p.setSoldCount(0);
        p.setStatus(1);
        productMapper.insert(p);
        products.add(p.getId());
        return p;
    }

    private UserCoupon newCoupon(long userId, Long merchantId, String threshold, String discount, LocalDateTime expireAt) {
        UserCoupon c = new UserCoupon();
        c.setUserId(userId);
        c.setTemplateId(ThreadLocalRandom.current().nextLong(1_000_000));
        c.setMerchantId(merchantId);
        c.setThresholdAmount(new BigDecimal(threshold));
        c.setDiscountAmount(new BigDecimal(discount));
        c.setStatus(0);
        c.setExpireAt(expireAt);
        userCouponMapper.insert(c);
        coupons.add(c.getId());
        return c;
    }

    private UserCoupon newCoupon(long userId, Long merchantId) {
        return newCoupon(userId, merchantId, "0.00", "20.00", LocalDateTime.now().plusDays(7));
    }

    private Order createOrder(long userId, Long productId, int quantity, Long couponId) {
        return orderCreateService.create(new OrderCreateCommand(userId, productId, quantity, couponId,
                UUID.randomUUID().toString(), quotedAmounts(userId, productId, quantity, couponId)));
    }

    private OrderService.AmountSnapshot quotedAmounts(long userId, Long productId, int quantity, Long couponId) {
        OrderService.Quote quote = orderService.quote(userId, productId, quantity, couponId);
        return new OrderService.AmountSnapshot(quote.originalAmount(), quote.discountAmount(), quote.payAmount());
    }

    private int stockOf(Long productId) {
        return productMapper.selectById(productId).getStock();
    }

    private long orderCountOf(long userId) {
        return orderMapper.selectCount(new LambdaQueryWrapper<Order>().eq(Order::getUserId, userId));
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("下单：带券，金额、库存、券状态都对")
    void createWithCoupon() {
        long userId = newUser();
        Product p = newProduct(1L, "100.00", 10);
        UserCoupon c = newCoupon(userId, 1L, "50.00", "20.00", LocalDateTime.now().plusDays(7));

        Order o = createOrder(userId, p.getId(), 1, c.getId());

        assertNotNull(o.getOrderNo());
        assertEquals(new BigDecimal("100.00"), o.getOriginalAmount());
        assertEquals(new BigDecimal("20.00"), o.getDiscountAmount());
        assertEquals(new BigDecimal("80.00"), o.getPayAmount());
        assertEquals(Order.WAIT_PAY, o.getStatus().intValue());
        assertTrue(o.getPayDeadline().isAfter(LocalDateTime.now()), "支付截止时间要在将来");

        assertEquals(9, stockOf(p.getId()));
        assertEquals(1, productMapper.selectById(p.getId()).getSoldCount().intValue());

        UserCoupon locked = userCouponMapper.selectById(c.getId());
        assertEquals(1, locked.getStatus().intValue(), "券要被锁成 1");
        assertEquals(o.getOrderNo(), locked.getOrderNo(), "券要记下是哪张单占的");
    }

    @Test
    @DisplayName("下单：数量 2，金额按单价 × 数量算")
    void createMultipliesPrice() {
        long userId = newUser();
        Product p = newProduct(1L, "30.00", 10);

        Order o = createOrder(userId, p.getId(), 3, null);

        assertEquals(new BigDecimal("90.00"), o.getOriginalAmount());
        assertEquals(new BigDecimal("90.00"), o.getPayAmount());
        assertEquals(7, stockOf(p.getId()));
    }

    @Test
    @DisplayName("库存不足：不下单、不写库")
    void stockNotEnough() {
        long userId = newUser();
        Product p = newProduct(1L, "100.00", 1);

        BizException e = assertThrows(BizException.class, () -> createOrder(userId, p.getId(), 2, null));
        assertEquals("库存不足", e.getMessage());

        assertEquals(1, stockOf(p.getId()), "库存不能被扣");
        assertEquals(0, orderCountOf(userId), "不能留下订单");
    }

    @Test
    @DisplayName("券不满门槛：抛错，且已经扣掉的库存要回滚")
    void couponBelowThresholdRollsBackStock() {
        long userId = newUser();
        Product p = newProduct(1L, "100.00", 10);
        UserCoupon c = newCoupon(userId, 1L, "200.00", "20.00", LocalDateTime.now().plusDays(7));

        BizException e = assertThrows(BizException.class,
                () -> createOrder(userId, p.getId(), 1, c.getId()));

        assertTrue(e.getMessage().contains("未满"), "错误信息要能说明原因，实际：" + e.getMessage());
        assertEquals(10, stockOf(p.getId()), "事务必须把库存回滚");
        assertEquals(0, userCouponMapper.selectById(c.getId()).getStatus().intValue(), "券不能被锁");
        assertEquals(0, orderCountOf(userId));
    }

    @Test
    @DisplayName("券已过期：拒绝，库存回滚")
    void expiredCouponRejected() {
        long userId = newUser();
        Product p = newProduct(1L, "100.00", 10);
        UserCoupon c = newCoupon(userId, 1L, "0.00", "20.00", LocalDateTime.now().minusDays(1));

        BizException e = assertThrows(BizException.class, () -> createOrder(userId, p.getId(), 1, c.getId()));
        assertEquals("优惠券已过期", e.getMessage());

        assertEquals(10, stockOf(p.getId()));
        assertEquals(0, orderCountOf(userId));
    }

    @Test
    @DisplayName("取消：库存按订单数量回补，券释放")
    void cancelRestoresStockAndCoupon() {
        long userId = newUser();
        Product p = newProduct(1L, "30.00", 10);
        UserCoupon c = newCoupon(userId, 1L);

        Order o = createOrder(userId, p.getId(), 3, c.getId());
        assertEquals(7, stockOf(p.getId()));

        orderService.cancel(userId, o.getOrderNo());

        assertEquals(10, stockOf(p.getId()), "买 3 件取消要退回 3 件，不能只退 1 件");
        assertEquals(0, productMapper.selectById(p.getId()).getSoldCount().intValue());
        assertEquals(Order.CANCELLED, orderMapper.selectById(o.getId()).getStatus().intValue());

        UserCoupon released = userCouponMapper.selectById(c.getId());
        assertEquals(0, released.getStatus().intValue(), "券要释放回可用");
        assertNull(released.getOrderNo(), "券上的订单号要清掉");
    }

    @Test
    @DisplayName("用别人的券：拒绝，且不暴露这张券是否存在")
    void otherUsersCouponRejected() {
        long owner = newUser();
        long buyer = newUser();
        Product p = newProduct(1L, "100.00", 10);
        UserCoupon c = newCoupon(owner, 1L);

        BizException e = assertThrows(BizException.class,
                () -> createOrder(buyer, p.getId(), 1, c.getId()));

        assertEquals("优惠券不可用", e.getMessage());
        assertEquals(10, stockOf(p.getId()));
        assertEquals(0, userCouponMapper.selectById(c.getId()).getStatus().intValue());
    }

    @Test
    @DisplayName("同一 requestId 提交两次：只出一张单")
    void idempotentByRequestId() {
        long userId = newUser();
        Product p = newProduct(1L, "100.00", 10);
        String requestId = UUID.randomUUID().toString();
        OrderService.AmountSnapshot expected = quotedAmounts(userId, p.getId(), 1, null);

        Order first = orderCreateService.create(new OrderCreateCommand(userId, p.getId(), 1, null, requestId, expected));
        Order second = orderCreateService.create(new OrderCreateCommand(userId, p.getId(), 1, null, requestId, expected));

        assertEquals(first.getOrderNo(), second.getOrderNo(), "重复提交要返回同一张单");
        assertEquals(1, orderCountOf(userId));
        assertEquals(9, stockOf(p.getId()), "库存只能扣一次");
    }

    @Test
    @DisplayName("并发抢库存：12 个用户抢 5 件，只有 5 单成功")
    void concurrentOrdersNeverOversell() throws Exception {
        Product p = newProduct(1L, "100.00", 5);
        int threads = 12;

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            long userId = newUser();
            futures.add(pool.submit(() -> {
                go.await();
                try {
                    createOrder(userId, p.getId(), 1, null);
                    ok.incrementAndGet();
                } catch (BizException e) {
                    assertEquals("库存不足", e.getMessage());
                    rejected.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        System.out.printf("%n[下单] 线程=%d 成功=%d 拒绝=%d 剩余库存=%d%n",
                threads, ok.get(), rejected.get(), stockOf(p.getId()));

        assertEquals(5, ok.get(), "库存只有 5 件，成功数不能超过它");
        assertEquals(0, stockOf(p.getId()), "库存不能为负");
        assertEquals(5, orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getProductId, p.getId())));
    }
}
