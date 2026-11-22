package com.locallife.coupon.seckill;

/**
 * Redis 里一次领取的当前状态。status 只有 QUEUED / SUCCESS / FAILED 三种。
 */
public record SeckillClaimState(
        String claimId,
        Long userId,
        Long templateId,
        String status,
        String reason,
        Long userCouponId,
        Integer claimCount,
        String attemptId) {}
