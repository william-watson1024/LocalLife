package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderNoGenerator;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderMapper orderMapper;
    private final ProductMapper productMapper;
    private final UserCouponMapper userCouponMapper;
    private final OrderNoGenerator orderNoGenerator;

    @Value("${order.pay-timeout-seconds:900}")
    private long payTimeoutSeconds;

    @Value("${order.max-quantity:9}")
    private int maxQuantity;

    public List<Order> myOrders(Long userId, Integer status) {
        return orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(status != null, Order::getStatus, status)
                .orderByDesc(Order::getCreatedAt));
    }

    public Order detail(Long userId, String orderNo) {
        Order o = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (o == null || !o.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return o;
    }

    /**
     * 下单。
     * <p>
     * 锁顺序固定为「先商品、后券」：一笔订单只碰这两行，顺序一致就不可能成环；
     * 商品是热点行，放前面能最早失败、持锁最短。
     * <p>
     * 库存和券的「能不能用」全部写在 UPDATE 的 WHERE 里。前面的 select 只负责给出
     * 可读的失败原因，不负责保证正确性——select 与 update 之间的窗口由行锁兜住。
     */
    @Transactional
    public Order create(Long userId, Long productId, Integer quantity, Long userCouponId) {
        int qty = normalizeQuantity(quantity);

        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }

        if (productMapper.deductStock(productId, qty) == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "库存不足");
        }

        BigDecimal originalAmount = product.getSalePrice()
                .multiply(BigDecimal.valueOf(qty))
                .setScale(2, RoundingMode.HALF_UP);

        String orderNo = orderNoGenerator.next();
        BigDecimal discountAmount = BigDecimal.ZERO;
        Long lockedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectById(userCouponId);
            requireUsableCoupon(coupon, userId, product, originalAmount);
            if (userCouponMapper.lock(coupon.getId(), userId, orderNo) == 0) {
                throw new BizException(ResultCode.BIZ_ERROR, "优惠券刚被别的订单占用，请重新选择");
            }
            // 券不能把订单减成负数
            discountAmount = coupon.getDiscountAmount().min(originalAmount);
            lockedCouponId = coupon.getId();
        }

        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setMerchantId(product.getMerchantId());
        order.setProductId(product.getId());
        order.setProductTitle(product.getTitle());
        order.setQuantity(qty);
        order.setOriginalAmount(originalAmount);
        order.setDiscountAmount(discountAmount);
        order.setPayAmount(originalAmount.subtract(discountAmount).setScale(2, RoundingMode.HALF_UP));
        order.setUserCouponId(lockedCouponId);
        order.setStatus(Order.WAIT_PAY);
        order.setPayDeadline(LocalDateTime.now().plusSeconds(payTimeoutSeconds));
        orderMapper.insert(order);
        return order;
    }

    private int normalizeQuantity(Integer quantity) {
        int qty = quantity == null ? 1 : quantity;
        if (qty < 1 || qty > maxQuantity) {
            throw new BizException(ResultCode.PARAM_ERROR, "购买数量需在 1–" + maxQuantity + " 之间");
        }
        return qty;
    }

    /**
     * 逐条给出「为什么不能用」，比一句「优惠券不可用」好排查。
     * 这些判断都是只读的，真正能不能用仍由 {@code lock} 的 WHERE 决定。
     */
    private void requireUsableCoupon(UserCoupon coupon, Long userId, Product product, BigDecimal originalAmount) {
        if (coupon == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "优惠券不存在");
        }
        if (!coupon.getUserId().equals(userId)) {
            // 不区分「不存在」和「不是你的」，免得拿别人的券 id 来试探
            throw new BizException(ResultCode.BIZ_ERROR, "优惠券不可用");
        }
        if (coupon.getStatus() == null || coupon.getStatus() != 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "优惠券已被使用或已锁定");
        }
        if (coupon.getExpireAt() == null || coupon.getExpireAt().isBefore(LocalDateTime.now())) {
            throw new BizException(ResultCode.BIZ_ERROR, "优惠券已过期");
        }
        if (coupon.getMerchantId() != null && !coupon.getMerchantId().equals(product.getMerchantId())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券不适用于此商家");
        }
        if (coupon.getThresholdAmount() != null && coupon.getThresholdAmount().compareTo(originalAmount) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "未满 " + coupon.getThresholdAmount() + " 元，无法使用该券");
        }
    }

    /** 取消：条件更新做守卫，影响行数为 0 就是状态不允许 */
    @Transactional
    public void cancel(Long userId, String orderNo) {
        Order o = detail(userId, orderNo);
        if (!close(o, Order.CANCELLED, false)) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单当前状态不允许取消");
        }
    }

    /**
     * 超时关单。返回 false 表示这条已经被别人处理了（用户取消、支付成功、或另一个消费者先到），
     * 调用方当成正常结果跳过即可，不要重试。
     */
    @Transactional
    public boolean closeExpired(Order order) {
        return close(order, Order.TIMEOUT_CLOSED, true);
    }

    public Order findByOrderNo(String orderNo) {
        return orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
    }

    /** 兜底扫描用：截止时间早于 before 的待支付订单。 */
    public List<Order> findExpiredBefore(LocalDateTime before, int limit) {
        return orderMapper.findExpired(before, limit);
    }

    /**
     * 关单的唯一入口：改状态、回补库存、释放券，三件事绑在一个事务里。
     * <p>
     * {@code requireDeadlinePassed} 是关单任务专用的保险：即使消息被提前投递
     * （时钟偏差、或者上游把 deadline 往后调了），也不会把还没到点的订单关掉。
     *
     * @return true 本次真正关掉了；false 说明状态已经不是待支付，什么都没改
     */
    private boolean close(Order o, int targetStatus, boolean requireDeadlinePassed) {
        LambdaUpdateWrapper<Order> guard = new LambdaUpdateWrapper<Order>()
                .eq(Order::getOrderNo, o.getOrderNo())
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, targetStatus)
                .set(Order::getClosedAt, LocalDateTime.now());
        if (requireDeadlinePassed) {
            guard.lt(Order::getPayDeadline, LocalDateTime.now());
        }
        if (orderMapper.update(null, guard) == 0) {
            return false;
        }

        productMapper.restoreStock(o.getProductId(), o.getQuantity() == null ? 1 : o.getQuantity());
        releaseCoupon(o.getOrderNo());
        return true;
    }

    /**
     * 释放券，顺手判过期。
     * <p>
     * 券在下单时是「没过期」才锁得上的，但订单可能挂着好几分钟，这期间它可能到期。
     * 直接置回 0 会让「我的券」里出现一张「未使用但已过期」的券，要等过期任务下一轮才修；
     * 放进同一条 UPDATE 里用 CASE 分流，关单这一刻状态就是对的。
     */
    private void releaseCoupon(String orderNo) {
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getOrderNo, orderNo)
                .eq(UserCoupon::getStatus, UserCoupon.LOCKED)
                .set(UserCoupon::getOrderNo, null)
                .setSql("status = CASE WHEN expire_at <= NOW() THEN 3 ELSE 0 END"));
    }
}
