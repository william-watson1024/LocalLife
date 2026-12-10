package com.locallife.coupon.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.shard.ShardRule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Redis outbox：listener 只写这里就 ACK；后台 worker 按 shard 批量落库。
 * <p>
 * 消息在 Redis list 里，提交成功后才 LTRIM；进程挂了，重启后还能继续消费。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillClaimOutbox {

    private static final String ACTIVE_KEY = "seckill:outbox:active";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    @Value("${coupon.seckill.outbox.enabled:false}")
    private boolean enabled;
    @Value("${coupon.seckill.outbox.ttl-hours:168}")
    private long ttlHours;

    boolean enabled() {
        return enabled;
    }

    String key(Long templateId, int shard) {
        return "seckill:outbox:" + templateId + ":" + shard;
    }

    void enqueue(SeckillClaimMessage message) {
        int shard = ShardRule.physicalShard(ShardRule.logicalShard(message.userId()));
        String key = key(message.templateId(), shard);
        redis.opsForList().rightPush(key, serialize(message));
        redis.expire(key, Math.max(1, ttlHours), TimeUnit.HOURS);
        redis.opsForSet().add(ACTIVE_KEY, String.valueOf(message.templateId()));
    }

    Set<String> activeTemplates() {
        Set<String> members = redis.opsForSet().members(ACTIVE_KEY);
        return members == null ? Set.of() : members;
    }

    List<SeckillClaimMessage> read(String key, int batchSize) {
        List<String> raws = redis.opsForList().range(key, 0, batchSize - 1);
        if (raws == null || raws.isEmpty()) {
            return List.of();
        }
        List<SeckillClaimMessage> messages = new ArrayList<>(raws.size());
        for (String raw : raws) {
            try {
                messages.add(objectMapper.readValue(raw, SeckillClaimMessage.class));
            } catch (Exception e) {
                log.warn("[秒杀 outbox] 消息解析失败 key={} raw={}", key, raw, e);
            }
        }
        return messages;
    }

    void trim(String key, int count) {
        redis.opsForList().trim(key, count, -1);
    }

    private String serialize(SeckillClaimMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            throw new IllegalStateException("秒杀 outbox 序列化失败", e);
        }
    }
}
