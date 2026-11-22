package com.locallife.coupon.seckill;

/**
 * 一次真实 Redis 预扣的恢复记录。
 * <p>
 * claimId 是业务幂等键；attemptId 是「第几次实际预扣」。缓存缺失后的重放会生成新的
 * attemptId，所以同一 claimId 下的多次预扣可以分别回补，不会把原成功预扣一起退掉。
 */
public record SeckillAttempt(
        String attemptId,
        String claimId,
        Long userId,
        Long templateId,
        Integer claimCount,
        String status) {}
