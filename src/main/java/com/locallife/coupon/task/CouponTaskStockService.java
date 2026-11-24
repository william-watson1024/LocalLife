package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * 定向发券的库存缓存。
 * <p>
 * Redis 只是前置挡板，最终防线永远是 {@code coupon_template.issued_count} 的条件更新。
 * 缓存缺失/Redis 故障时返回 -1，调用方继续走 DB，不把发券卡死。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskStockService {

    private final StringRedisTemplate redis;
    private final RedisScript<Long> couponTaskStock;
    private final CouponTaskProperties properties;

    public static String key(Long templateId) {
        return "coupon:task:stock:" + templateId;
    }

    /** 首次按 DB 余量初始化；已有值不覆盖，避免把正在扣的库存重置。 */
    public void ensure(Long templateId, int remaining) {
        try {
            redis.opsForValue().setIfAbsent(key(templateId), String.valueOf(Math.max(remaining, 0)),
                    Duration.ofHours(properties.getStockTtlHours()));
        } catch (RuntimeException e) {
            log.warn("[定向发券] 初始化库存缓存失败 templateId={}", templateId, e);
        }
    }

    /** 没有在途批次时按 DB 余量覆盖：修正“stage 后崩在台账前”留下的重复扣减。 */
    public void reset(Long templateId, int remaining) {
        try {
            redis.opsForValue().set(key(templateId), String.valueOf(Math.max(remaining, 0)),
                    Duration.ofHours(properties.getStockTtlHours()));
        } catch (RuntimeException e) {
            log.warn("[定向发券] 重置库存缓存失败 templateId={}", templateId, e);
        }
    }

    /** @return 1 成功；0 不足；-1 Redis 不可用/未初始化，调用方回落 DB */
    public long deduct(Long templateId, int count) {
        try {
            Long result = redis.execute(couponTaskStock, List.of(key(templateId)),
                    String.valueOf(count));
            return result == null ? -1 : result;
        } catch (RuntimeException e) {
            log.warn("[定向发券] 扣减库存缓存失败 templateId={} count={}", templateId, count, e);
            return -1;
        }
    }

    /** 当前缓存余量；Redis 不可用或 key 不存在返回 -1。 */
    public long remaining(Long templateId) {
        try {
            String value = redis.opsForValue().get(key(templateId));
            return value == null ? -1 : Long.parseLong(value);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    public void restore(Long templateId, int count) {
        if (count <= 0) return;
        try {
            redis.opsForValue().increment(key(templateId), count);
        } catch (RuntimeException e) {
            log.warn("[定向发券] 回补库存缓存失败 templateId={} count={}", templateId, count, e);
        }
    }

    /** 任务结束后删掉缓存，下次按 DB 重建；失败也不影响最终账本。 */
    public void clear(Long templateId) {
        try {
            redis.delete(key(templateId));
        } catch (RuntimeException e) {
            log.warn("[定向发券] 清理库存缓存失败 templateId={}", templateId, e);
        }
    }
}
