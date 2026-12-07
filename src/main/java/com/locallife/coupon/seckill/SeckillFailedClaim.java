package com.locallife.coupon.seckill;

/**
 * 把一次 claim 写成 FAILED 终态所需的最小字段集。
 * <p>
 * 看门狗、MQ 发送失败补偿、consumer 限领失败都走同一个唯一键竞争入口，
 * claimCount 传 0 或负数时由写入方归一成 1。
 */
public record SeckillFailedClaim(
        String claimId,
        String attemptId,
        Long userId,
        Long templateId,
        int claimCount,
        String reason) {}
