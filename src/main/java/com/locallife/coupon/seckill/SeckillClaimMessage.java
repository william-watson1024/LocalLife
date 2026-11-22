package com.locallife.coupon.seckill;

import java.math.BigDecimal;

/**
 * 秒杀请求发给 RocketMQ 的消息体。
 * <p>
 * 带券的快照字段，consumer 落 user_coupon 时不用再回查模板；模板状态、
 * 发行量、时间窗仍以 MySQL 为准，consumer 会重新校验。
 */
public record SeckillClaimMessage(
        String claimId,
        String attemptId,
        Long userId,
        Long templateId,
        long claimAt,
        long expireAt,
        int claimCount,
        int perUserLimit,
        Long merchantId,
        BigDecimal thresholdAmount,
        BigDecimal discountAmount,
        int validDays) {}
