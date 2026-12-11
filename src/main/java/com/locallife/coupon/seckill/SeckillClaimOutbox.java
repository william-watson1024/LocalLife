package com.locallife.coupon.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.shard.ShardRule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Redis Streams outbox：每个 (templateId, shard) 一个 stream，listener XADD 后即可 ACK。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillClaimOutbox {

    private static final String ACTIVE_KEY = "seckill:stream:active";
    private static final String PAYLOAD = "payload";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    @Value("${coupon.seckill.outbox.enabled:false}")
    private boolean enabled;
    @Value("${coupon.seckill.outbox.group:seckill-batch}")
    private String group;
    @Value("${coupon.seckill.outbox.ttl-hours:168}")
    private long ttlHours;

    boolean enabled() {
        return enabled;
    }

    String group() {
        return group;
    }

    String key(Long templateId, int shard) {
        return "seckill:stream:" + templateId + ":" + shard;
    }

    String consumer(int shard) {
        return "worker-" + shard;
    }

    void enqueue(SeckillClaimMessage message) {
        int shard = ShardRule.physicalShard(ShardRule.logicalShard(message.userId()));
        String key = key(message.templateId(), shard);
        redis.opsForStream().add(key, Map.of(PAYLOAD, serialize(message)));
        redis.expire(key, Math.max(1, ttlHours), TimeUnit.HOURS);
        ensureGroup(key);
        redis.opsForSet().add(ACTIVE_KEY, key);
    }

    void ensureGroup(String key) {
        try {
            redis.opsForStream().createGroup(key, ReadOffset.from("0"), group);
        } catch (RuntimeException e) {
            if (!isBusyGroup(e)) {
                throw e;
            }
        }
    }

    Set<String> activeStreams() {
        Set<String> members = redis.opsForSet().members(ACTIVE_KEY);
        return members == null ? Set.of() : members;
    }

    private String serialize(SeckillClaimMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            throw new IllegalStateException("秒杀 stream 序列化失败", e);
        }
    }

    private static boolean isBusyGroup(Throwable e) {
        Throwable current = e;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && message.contains("BUSYGROUP")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
