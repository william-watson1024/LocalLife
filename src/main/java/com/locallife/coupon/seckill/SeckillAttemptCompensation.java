package com.locallife.coupon.seckill;

/**
 * 一次 Redis 预扣的回补参数。
 * <p>
 * attemptId 定位具体那次预扣（Lua 按 attempt 状态保证同一次只回补一次）；
 * claimId/userId/templateId 用于回补用户次数和活动库存；
 * stockMode 决定库存处理方式：{@code zero} 只清 pending，{@code increment} 把库存加回去。
 */
public record SeckillAttemptCompensation(
        String attemptId,
        String claimId,
        Long userId,
        Long templateId,
        String reason,
        String stockMode) {}
