package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 优惠券在下单链路里的判定与锁定。
 * <p>
 * 报价（只读）和落单（写）对「券能不能用」必须给出同一个结论，所以判定收在这里：
 * 报价走 {@link #evaluate} 拿到可读原因，落单走 {@link #lock} 把条件落到 UPDATE 的 WHERE 里。
 * <p>
 * 并发安全不靠这里的选择查询，而是 {@link UserCouponMapper#lock} 的状态条件：
 * 同时读到可用时只有一个请求能把状态从 0 改成 1。
 */
@Service
@RequiredArgsConstructor
public class OrderCouponService {

    private final UserCouponMapper userCouponMapper;

    /** 券不可用的原因；null 表示可用。下单和报价共用同一套判定顺序。 */
    public enum CouponIssue {
        MISSING,
        NOT_OWNER,
        NOT_UNUSED,
        EXPIRED,
        MERCHANT_MISMATCH,
        BELOW_THRESHOLD
    }

    /** 报价用的券结论：可用时带券 id 与抵扣额，不可用时只给对外话术。 */
    public record CouponSelection(Long couponId, BigDecimal discountAmount, boolean applied,
                                  String reason) {

        static CouponSelection none() {
            return new CouponSelection(null, BigDecimal.ZERO, false, null);
        }

        static CouponSelection unavailable() {
            return new CouponSelection(null, BigDecimal.ZERO, false, "优惠券不可用");
        }
    }

    /** 锁券结果：券 id 与本次可抵扣金额；没用券时 couponId 为 null、抵扣为 0。 */
    public record CouponLock(Long couponId, BigDecimal discountAmount) {}

    /**
     * 报价侧判定：不改变券状态，券不可用时返回未抵扣的原价和统一话术，
     * 不区分「不存在」与「不是本人」，避免拿券 id 试探归属。
     */
    public CouponSelection evaluate(Long userId, Long userCouponId, Long merchantId,
                                    BigDecimal originalAmount) {
        if (userCouponId == null) {
            return CouponSelection.none();
        }
        UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
        if (checkCoupon(coupon, userId, merchantId, originalAmount) != null) {
            return CouponSelection.unavailable();
        }
        return new CouponSelection(coupon.getId(), coupon.getDiscountAmount().min(originalAmount),
                true, null);
    }

    /**
     * 落单侧锁券：先给出可读失败原因，再靠条件 UPDATE 抢锁。
     *
     * @throws BizException 券不可用或刚被别的订单占用
     */
    public CouponLock lock(Long userId, Long merchantId, Long userCouponId,
                           BigDecimal originalAmount, String orderNo) {
        if (userCouponId == null) {
            return new CouponLock(null, BigDecimal.ZERO);
        }
        UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
        CouponIssue issue = checkCoupon(coupon, userId, merchantId, originalAmount);
        if (issue != null) {
            throw new BizException(ResultCode.BIZ_ERROR, couponMessage(issue, coupon));
        }
        if (userCouponMapper.lock(coupon.getId(), userId, orderNo) == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "优惠券刚被别的订单占用，请重新选择");
        }
        // 券不能把订单减成负数
        return new CouponLock(coupon.getId(), coupon.getDiscountAmount().min(originalAmount));
    }

    /**
     * 校验券能否用于这笔订单。单菜品路径的商家取自商品，购物车路径直接传结算商家，
     * 两条路径共用同一套规则，避免平台券只通了一条路。
     */
    private CouponIssue checkCoupon(UserCoupon coupon, Long userId, Long merchantId,
                                    BigDecimal originalAmount) {
        if (coupon == null) {
            return CouponIssue.MISSING;
        }
        if (!coupon.getUserId().equals(userId)) {
            return CouponIssue.NOT_OWNER;
        }
        if (!Objects.equals(coupon.getStatus(), 0)) {
            return CouponIssue.NOT_UNUSED;
        }
        if (coupon.getExpireAt() == null || coupon.getExpireAt().isBefore(LocalDateTime.now())) {
            return CouponIssue.EXPIRED;
        }
        if (coupon.getMerchantId() != null && !coupon.getMerchantId().equals(merchantId)) {
            return CouponIssue.MERCHANT_MISMATCH;
        }
        if (coupon.getThresholdAmount() != null
                && coupon.getThresholdAmount().compareTo(originalAmount) > 0) {
            return CouponIssue.BELOW_THRESHOLD;
        }
        return null;
    }

    /**
     * 下单侧的券错误文案。不存在与不是本人统一成「优惠券不可用」，
     * 不让调用方靠错误信息区分「这张券不存在」和「这张券是别人的」。
     */
    private String couponMessage(CouponIssue issue, UserCoupon coupon) {
        return switch (issue) {
            case MISSING, NOT_OWNER -> "优惠券不可用";
            case NOT_UNUSED -> "优惠券已被使用或已锁定";
            case EXPIRED -> "优惠券已过期";
            case MERCHANT_MISMATCH -> "该券不适用于此商家";
            case BELOW_THRESHOLD -> "未满 " + coupon.getThresholdAmount() + " 元，无法使用该券";
        };
    }
}
