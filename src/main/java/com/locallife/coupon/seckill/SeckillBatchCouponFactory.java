package com.locallife.coupon.seckill;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.UserCoupon;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.TimeUnit;

final class SeckillBatchCouponFactory {

    private SeckillBatchCouponFactory() {
    }

    static CouponClaim claim(SeckillClaimMessage msg, int status, String reason,
                             Long userCouponId, int claimCount) {
        LocalDateTime now = LocalDateTime.now();
        CouponClaim claim = new CouponClaim();
        claim.setId(IdWorker.getId());
        claim.setClaimId(msg.claimId());
        claim.setAttemptId(msg.attemptId());
        claim.setUserId(msg.userId());
        claim.setTemplateId(msg.templateId());
        claim.setUserCouponId(userCouponId);
        claim.setClaimCount(claimCount);
        claim.setStatus(status);
        claim.setFailReason(reason);
        claim.setCreatedAt(now);
        claim.setUpdatedAt(now);
        return claim;
    }

    static UserCoupon coupon(SeckillClaimMessage msg) {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(IdWorker.getId());
        coupon.setUserId(msg.userId());
        coupon.setTemplateId(msg.templateId());
        coupon.setMerchantId(msg.merchantId());
        coupon.setThresholdAmount(msg.thresholdAmount() == null
                ? BigDecimal.ZERO : msg.thresholdAmount());
        coupon.setDiscountAmount(msg.discountAmount() == null
                ? BigDecimal.ZERO : msg.discountAmount());
        coupon.setStatus(UserCoupon.UNUSED);
        long expireAt = msg.expireAt() > 0
                ? msg.expireAt()
                : msg.claimAt() + TimeUnit.DAYS.toMillis(Math.max(1, msg.validDays()));
        coupon.setExpireAt(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(expireAt), ZoneId.systemDefault()));
        return coupon;
    }
}
