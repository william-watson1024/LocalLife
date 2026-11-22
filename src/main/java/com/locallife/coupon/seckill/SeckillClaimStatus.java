package com.locallife.coupon.seckill;

/**
 * 领取状态查询结果。UNKNOWN 表示 Redis 和 coupon_claim 都没有记录，
 * 通常是消息还没被消费或已经过期，前端应提示稍后看「我的券」。
 */
public record SeckillClaimStatus(
        String claimId,
        Long templateId,
        String status,
        Long userCouponId,
        String reason,
        Integer claimCount) {}
