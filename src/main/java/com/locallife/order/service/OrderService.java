package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderNoGenerator;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    public static final String VOUCHER_USAGE_NOTE = "到店出示券码，由商户核销；每单限用一次，核销后不可退款。";

    private final OrderMapper orderMapper;
    private final ProductMapper productMapper;
    private final UserCouponMapper userCouponMapper;
    private final MerchantMapper merchantMapper;
    private final PaymentRefundMapper refundMapper;
    private final OrderNoGenerator orderNoGenerator;

    @Value("${order.pay-timeout-seconds:900}")
    private long payTimeoutSeconds;

    @Value("${order.max-quantity:9}")
    private int maxQuantity;

    public PageResult<Order> myOrders(Long userId, Integer status, PageQuery query) {
        Page<Order> page = orderMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(status != null, Order::getStatus, status)
                        // id 兜住同一毫秒创建的订单，翻页不重不漏
                        .orderByDesc(Order::getCreatedAt)
                        .orderByDesc(Order::getId));
        // 只给当前页补退款字段：原先是在整表结果上补，分页后没必要也没法一次拿全
        fillRefundStates(page.getRecords());
        return PageResult.of(page);
    }

    public Order detail(Long userId, String orderNo) {
        Order o = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (o == null || !o.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        fillRefundState(o, findUserRefund(orderNo));
        return o;
    }

    /**
     * 到店券。只认本人订单，状态不再是「已支付」时给出可读的业务错误。
     * <p>
     * 历史单可能没有券码（券码是后加的能力），这里如实返回 null 并留一条 warn，
     * 不回填、不伪造——前端会提示刷新重试，演示用新单即可。
     */
    public Voucher voucher(Long userId, String orderNo) {
        Order o = detail(userId, orderNo);
        int status = o.getStatus() == null ? 0 : o.getStatus();
        if (status == Order.WAIT_PAY) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单未支付");
        }
        if (status == Order.CANCELLED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已取消");
        }
        if (status == Order.TIMEOUT_CLOSED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已超时");
        }
        if (status == Order.ABNORMAL) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单异常");
        }
        if (status == Order.REFUNDING) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单退款中，券码已失效");
        }
        if (status == Order.REFUNDED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已退款");
        }
        // 已核销的券仍要能看：用户到店用完，回来查记录、给店员看核销时间都靠它
        if (status != Order.PAID && status != Order.VERIFIED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态不支持查看券码");
        }

        Merchant merchant = merchantMapper.selectById(o.getMerchantId());
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        if (!StringUtils.hasText(o.getVoucherCode())) {
            log.warn("[到店券] 已支付订单缺少券码 orderNo={}", orderNo);
        }

        return new Voucher(
                o.getOrderNo(),
                StringUtils.hasText(o.getVoucherCode()) ? o.getVoucherCode() : null,
                o.getStatus(),
                o.getPaidAt(),
                o.getVerifiedAt(),
                o.getProductTitle(),
                o.getQuantity(),
                o.getPayAmount(),
                merchant.getId(),
                merchant.getName(),
                merchant.getAddress(),
                merchant.getPhone(),
                merchant.getBusinessHours(),
                VOUCHER_USAGE_NOTE);
    }

    public record Voucher(
            String orderNo,
            String voucherCode,
            Integer status,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            Long merchantId,
            String merchantName,
            String merchantAddress,
            String merchantPhone,
            String businessHours,
            String usageNote) {}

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

    /** 列表一次批量取退款状态，避免每张订单各查一次。 */
    private void fillRefundStates(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return;
        }
        List<String> orderNos = orders.stream().map(Order::getOrderNo).toList();
        List<PaymentRefund> refunds = refundMapper.selectList(new LambdaQueryWrapper<PaymentRefund>()
                .in(PaymentRefund::getOrderNo, orderNos)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId));
        Map<String, PaymentRefund> latestByOrder = new HashMap<>();
        for (PaymentRefund refund : refunds) {
            latestByOrder.putIfAbsent(refund.getOrderNo(), refund);
        }
        for (Order order : orders) {
            fillRefundState(order, latestByOrder.get(order.getOrderNo()));
        }
    }

    private void fillRefundState(Order order, PaymentRefund refund) {
        if (order == null || refund == null) {
            return;
        }
        order.setRefundStatus(refund.getStatus());
        order.setRefundReason(refund.getReason());
        order.setRefundedAt(refund.getRefundedAt());
        order.setRefundLastError(refund.getLastError());
    }

    private PaymentRefund findUserRefund(String orderNo) {
        return refundMapper.selectOne(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId)
                .last("LIMIT 1"));
    }
}
