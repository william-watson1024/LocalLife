package com.locallife.coupon.seckill;

/**
 * 抢券接口的返回。status 为 QUEUED 时前端拿 claimId 轮询；
 * 重复 requestId 时可能直接返回 SUCCESS/FAILED。
 */
public record SeckillStartResult(
        String claimId,
        String status,
        Long templateId,
        Long userCouponId,
        String reason,
        Long remaining) {}
