package com.locallife.coupon;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.job.CouponExpireJob;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.OrderCreateCommand;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.service.PaymentCallbackService;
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
 * 券状态机闭环：0 未使用 / 1 已锁定 / 2 已使用 / 3 已过期。
 * <p>
 * 这里盯的不是「状态字段存在」，而是「谁负责把它推到下一步」：
 * <ul>
 *   <li>下单 → 1（{@code lock}）</li>
 *   <li>支付成功 → 2（{@code markUsed}，走真实回调入口）</li>
 *   <li>关单 → 0，若此刻已过期则直接 3（{@code releaseCoupon} 的 CASE）</li>
 *   <li>过期任务 → 3，但只碰 0，不碰 1（{@code CouponExpireJob}）</li>
 * </ul>
 */
@SpringBootTest
class CouponStatusTest {

    @Autowired OrderService orderService;
    @Autowired OrderCreateService orderCreateService;
    @Autowired OrderMapper orderMapper;
    @Autowired ProductMapper productMapper;
    @Autowired UserCouponMapper userCouponMapper;
    @Autowired PaymentCallbackService callbackService;
    @Autowired PaymentRecordMapper recordMapper;
    @Autowired MockPaymentGateway gateway;
    @Autowired CouponExpireJob couponExpireJob;

    private final List<Long> users = new ArrayList<>();
    private final List<Long> products = new ArrayList<>();
    private final List<String> orderNos = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String orderNo : orderNos) {
            recordMapper.delete(new LambdaQueryWrapper<PaymentRecord>()
                    .eq(PaymentRecord::getOrderNo, orderNo));
        }
        for (Long userId : users) {
            orderMapper.delete(new LambdaQueryWrapper<Order>().eq(Order::getUserId, userId));
            userCouponMapper.delete(new LambdaQueryWrapper<UserCoupon>()
                    .eq(UserCoupon::getUserId, userId));
        }
        for (Long id : products) productMapper.deleteById(id);
        users.clear();
        products.clear();
        orderNos.clear();
    }

    private long newUser() {
        long id = 74_000_000L + ThreadLocalRandom.current().nextInt(1_000_000);
        users.add(id);
        return id;
    }

    private Product newProduct() {
        Product p = new Product();
        p.setMerchantId(1L);
        p.setTitle("券状态测试套餐");
        p.setDescription("");
        p.setOriginalPrice(new BigDecimal("120.00"));
        p.setSalePrice(new BigDecimal("100.00"));
        p.setStock(50);
        p.setSoldCount(0);
        p.setStatus(1);
        productMapper.insert(p);
        products.add(p.getId());
        return p;
    }

    private UserCoupon newCoupon(long userId, LocalDateTime expireAt) {
        UserCoupon c = new UserCoupon();
        c.setUserId(userId);
        c.setTemplateId(ThreadLocalRandom.current().nextLong(1_000_000_000L));
        c.setMerchantId(1L);
        c.setThresholdAmount(new BigDecimal("50.00"));
        c.setDiscountAmount(new BigDecimal("20.00"));
        c.setStatus(UserCoupon.UNUSED);
        c.setExpireAt(expireAt);
        userCouponMapper.insert(c);
        return c;
    }

    private Order createOrder(long userId, Product product, UserCoupon coupon) {
        Long couponId = coupon == null ? null : coupon.getId();
        OrderService.Quote quote = orderService.quote(userId, product.getId(), 1, couponId);
        OrderService.AmountSnapshot expected = new OrderService.AmountSnapshot(
                quote.originalAmount(), quote.discountAmount(), quote.payAmount());
        Order o = orderCreateService.create(new OrderCreateCommand(userId, product.getId(), 1, couponId,
                UUID.randomUUID().toString(), expected));
        orderNos.add(o.getOrderNo());
        return o;
    }

    /** 走真实的回调入口（含验签），不绕过 {@code PaymentCallbackService#handle} */
    private boolean deliver(Order order) {
        MockPaymentGateway.SignedCallback cb =
                gateway.buildCallback(new PaymentOrder(order.getOrderNo(), order.getUserId(),
                        order.getPayAmount(), order.getPayDeadline()), "MOCK-COUPON-" + System.nanoTime());
        return callbackService.handle(MockPaymentGateway.CHANNEL, cb.body(), cb.headers());
    }

    private int statusOf(long couponId) {
        return userCouponMapper.selectById(couponId).getStatus();
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("支付成功：券从已锁定变已使用，记下使用时间，订单号留着")
    void paidOrderMarksCouponUsed() {
        long userId = newUser();
        Product product = newProduct();
        UserCoupon coupon = newCoupon(userId, LocalDateTime.now().plusDays(7));
        Order order = createOrder(userId, product, coupon);

        UserCoupon locked = userCouponMapper.selectById(coupon.getId());
        assertEquals(UserCoupon.LOCKED, locked.getStatus().intValue(), "下单只锁券，还不算用掉");
        assertEquals(order.getOrderNo(), locked.getOrderNo());
        assertNull(locked.getUsedAt());

        assertTrue(deliver(order));
        assertEquals(Order.PAID, orderMapper.selectById(order.getId()).getStatus().intValue());

        UserCoupon used = userCouponMapper.selectById(coupon.getId());
        assertEquals(UserCoupon.USED, used.getStatus().intValue(), "付了钱券才算用掉");
        assertNotNull(used.getUsedAt(), "要记下使用时间");
        assertEquals(order.getOrderNo(), used.getOrderNo(), "订单号留着，才能追到用在哪张单");
    }

    @Test
    @DisplayName("取消订单：券退回未使用，订单号清空")
    void cancelReleasesCoupon() {
        long userId = newUser();
        Product product = newProduct();
        UserCoupon coupon = newCoupon(userId, LocalDateTime.now().plusDays(7));
        Order order = createOrder(userId, product, coupon);

        orderService.cancel(userId, order.getOrderNo());

        UserCoupon released = userCouponMapper.selectById(coupon.getId());
        assertEquals(UserCoupon.UNUSED, released.getStatus().intValue());
        assertNull(released.getOrderNo(), "释放之后不能还挂着订单号");
    }

    @Test
    @DisplayName("关单时券已到期：直接落已过期，不回未使用")
    void cancelWithExpiredCouponLandsOnExpired() {
        long userId = newUser();
        Product product = newProduct();
        UserCoupon coupon = newCoupon(userId, LocalDateTime.now().plusDays(7));
        Order order = createOrder(userId, product, coupon);

        // 下单时券没过期才锁得上；把有效期拨到过去，模拟「订单还挂着，券先到期了」
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getId, coupon.getId())
                .set(UserCoupon::getExpireAt, LocalDateTime.now().minusHours(1)));

        orderService.cancel(userId, order.getOrderNo());

        assertEquals(UserCoupon.EXPIRED, statusOf(coupon.getId()),
                "已经过期的券不能退成未使用");
        assertNull(userCouponMapper.selectById(coupon.getId()).getOrderNo());
    }

    @Test
    @DisplayName("过期任务：只把「未使用且已过期」推到已过期，锁定的和没过期的都不动")
    void expireJobOnlyTouchesExpiredUnused() {
        long userId = newUser();

        UserCoupon expiredUnused = newCoupon(userId, LocalDateTime.now().minusMinutes(1));
        UserCoupon stillValid = newCoupon(userId, LocalDateTime.now().plusDays(1));

        // 锁定 + 已过期：挂在订单上，归订单管，任务不能动
        UserCoupon lockedExpired = newCoupon(userId, LocalDateTime.now().minusMinutes(1));
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getId, lockedExpired.getId())
                .set(UserCoupon::getStatus, UserCoupon.LOCKED)
                .set(UserCoupon::getOrderNo, "FAKE-" + System.nanoTime()));

        assertTrue(couponExpireJob.runOnce() >= 1, "库里至少有一张过期的未使用券");

        assertEquals(UserCoupon.EXPIRED, statusOf(expiredUnused.getId()));
        assertEquals(UserCoupon.UNUSED, statusOf(stillValid.getId()), "没过期不能动");
        assertEquals(UserCoupon.LOCKED, statusOf(lockedExpired.getId()), "锁定的券归订单管");
    }

    @Test
    @DisplayName("没用券的订单：支付回调正常入账，不因券不存在而失败")
    void paidOrderWithoutCouponStillWorks() {
        long userId = newUser();
        Product product = newProduct();
        Order order = createOrder(userId, product, null);
        assertNull(order.getUserCouponId());

        assertTrue(deliver(order));
        assertEquals(Order.PAID, orderMapper.selectById(order.getId()).getStatus().intValue());
    }
}
