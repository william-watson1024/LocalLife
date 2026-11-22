package com.locallife.coupon.seckill;

import java.math.BigDecimal;

/**
 * 秒杀活动在 Redis 里的热数据快照。
 * <p>
 * 只放抢券热路径需要的字段：库存、时间窗、限领和 user_coupon 的快照值。
 * 券模板本身仍在 MySQL，key 丢了可以按模板重建。
 */
public record SeckillMeta(
        Long templateId,
        long stock,
        long startAt,
        long endAt,
        int total,
        int perUserLimit,
        Long merchantId,
        BigDecimal thresholdAmount,
        BigDecimal discountAmount,
        int validDays) {

    public boolean started(long now) {
        return startAt <= 0 || now >= startAt;
    }

    public boolean ended(long now) {
        return endAt > 0 && now >= endAt;
    }
}
