package com.locallife.order.support;

import com.locallife.common.id.CanonicalId;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/** 下单认领和已提交订单号的缓存；未命中时由持久查单找回结果。 */
@Component
@RequiredArgsConstructor
public class OrderIdempotencyCache {

    public static final String PENDING = "PENDING";

    private final StringRedisTemplate redis;
    private final RedisScript<Long> releaseOrderIdempotent;

    @Value("${order.idempotent-ttl-minutes:5}")
    private long completedTtlMinutes;

    @Value("${order.idempotent-pending-seconds:60}")
    private long pendingTtlSeconds;

    /** requestId 必须已经过 CanonicalId 归一化，保证 Redis key 与 MySQL 唯一键同一形态。 */
    public String key(Long userId, CanonicalId requestId) {
        return "order:idem:" + userId + ":" + requestId.value();
    }

    public String read(String key) {
        return redis.opsForValue().get(key);
    }

    public boolean claim(String key, String owner) {
        Boolean claimed = redis.opsForValue().setIfAbsent(
                key, owner, Duration.ofSeconds(pendingTtlSeconds));
        if (claimed == null) throw new IllegalStateException("幂等认领未返回结果");
        return claimed;
    }

    public boolean isPending(String value) {
        // 兼容改造前尚未过期的 PENDING 键。
        return PENDING.equals(value) || value.startsWith(PENDING + ":");
    }

    /** 只写入已提交订单的固定映射，重复补写相同订单号是幂等的。 */
    public void complete(Long userId, CanonicalId requestId, String orderNo) {
        redis.opsForValue().set(key(userId, requestId), orderNo,
                Duration.ofMinutes(completedTtlMinutes));
    }

    public void release(String key, String expected) {
        redis.execute(releaseOrderIdempotent, List.of(key), expected);
    }
}
