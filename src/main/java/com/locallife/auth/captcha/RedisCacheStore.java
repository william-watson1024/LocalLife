package com.locallife.auth.captcha;

import cloud.tianai.captcha.cache.CacheStore;
import cloud.tianai.captcha.common.AnyMap;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 把 tianai 的滑块答案从 JVM 内存搬到 Redis。
 * <p>
 * 换掉进程内缓存的原因：
 * <ul>
 *   <li>服务重启，正在答题的用户全部失效；</li>
 *   <li>起第二个实例时，A 实例发题、B 实例校验必然对不上。</li>
 * </ul>
 * <p>
 * 两个细节：
 * <ol>
 *   <li>{@code getAndRemoveCache} 用 Redis 的 GETDEL，一次完成「取 + 删」，
 *       否则并发校验同一个 captchaId 又能双穿；</li>
 *   <li>答案里的 percentage 是 Float，JSON 往返会变成 Double，
 *       不转回去会让库里的 {@code getFloat} 抛类型转换异常。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisCacheStore implements CacheStore {

    private static final String PREFIX = "captcha:store:";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final RedisScript<Long> incrByWithTtl;

    @Override
    public AnyMap getCache(String key) {
        return read(redis.opsForValue().get(PREFIX + key));
    }

    @Override
    public AnyMap getAndRemoveCache(String key) {
        return read(redis.opsForValue().getAndDelete(PREFIX + key));
    }

    @Override
    public boolean setCache(String key, AnyMap value, Long expire, TimeUnit unit) {
        try {
            String json = objectMapper.writeValueAsString(value);
            Duration ttl = Duration.ofMillis(unit.toMillis(expire == null ? 120_000L : expire));
            redis.opsForValue().set(PREFIX + key, json, ttl);
            return true;
        } catch (Exception e) {
            log.warn("写入验证码答案失败 key={}", key, e);
            return false;
        }
    }

    @Override
    public Long incr(String key, long delta, Long expire, TimeUnit unit) {
        long ttlMillis = expire == null ? 0 : unit.toMillis(expire);
        return redis.execute(incrByWithTtl, List.of(PREFIX + key),
                String.valueOf(delta), String.valueOf(ttlMillis));
    }

    @Override
    public Long getLong(String key) {
        String v = redis.opsForValue().get(PREFIX + key);
        if (v == null) return null;
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private AnyMap read(String json) {
        if (json == null) return null;
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            Map<String, Object> fixed = new HashMap<>(raw.size());
            raw.forEach((k, v) -> {
                // JSON 没有 float 类型，回来是 Double；库里的 getFloat 会强转
                fixed.put(k, v instanceof Double d ? d.floatValue() : v);
            });
            return new AnyMap(fixed);
        } catch (Exception e) {
            log.warn("解析验证码答案失败", e);
            return null;
        }
    }
}