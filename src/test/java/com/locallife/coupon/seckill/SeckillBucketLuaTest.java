package com.locallife.coupon.seckill;

import com.locallife.common.redis.RedisScripts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 传 -Dseckill.redis.port 指定测试 Redis。每个用例独立命名空间，不清库。 */
@EnabledIfSystemProperty(named = "seckill.redis.port", matches = "[0-9]+")
class SeckillBucketLuaTest {
    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private final RedisScripts scripts = new RedisScripts();
    private final String key = "test:bucket:" + UUID.randomUUID();
    private final List<String> keys = List.of(key, key + ":users", key + ":claim", key + ":pending", key + ":attempt");
    private final long now = System.currentTimeMillis();

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory("127.0.0.1", Integer.getInteger("seckill.redis.port"));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
    }

    @AfterAll
    static void close() {
        factory.destroy();
    }

    @AfterEach
    void clean() {
        redis.delete(keys);
        redis.delete(List.of(key + ":wait:0", key + ":wait:1"));
    }

    private void stock(int a, int b) {
        redis.opsForHash().putAll(key, Map.of("epoch", "v1", "stock:0", "" + a, "stock:1", "" + b,
                "total", "10", "stock", "" + (a + b), "stockRevision", "r1"));
    }

    private List<Object> claim(String bucket) {
        return redis.execute(scripts.seckillClaim(), keys, "42", "" + now, "claim", "9", "60000",
                "" + (now + 60000), "try", bucket);
    }

    private Long compensate(String mode) {
        return redis.execute(scripts.seckillCompensate(), keys, "42", "try", "claim", "9", "FAILED", mode, "60000");
    }

    private void assertStock(int a, int b) {
        assertEquals(List.of("" + a, "" + b, "" + (a + b)),
                redis.opsForHash().multiGet(key, List.of("stock:0", "stock:1", "stock")));
    }

    @ParameterizedTest
    @CsvSource({"0,1,3,1", "1,2,2,2"})
    void deductAndRefundOnlyReservationBucket(String bucket, int a, int b, long remaining) {
        stock(2, 3);
        assertEquals(List.of(1L, 4L, 1L, remaining), claim(bucket));
        assertStock(a, b);
        assertEquals(5L, claim(bucket).getFirst());
        assertEquals(1L, compensate("increment"));
        assertEquals(0L, compensate("increment"));
        assertStock(2, 3);
    }

    @Test
    void zeroOnlyAffectsFailedBucket() {
        stock(2, 3);
        claim("1");
        compensate("zero");
        assertStock(2, 0);
    }

    @Test
    void staleAttemptCannotInflateRebuiltStock() {
        stock(2, 3);
        claim("1");
        redis.opsForHash().put(key, "epoch", "v2");
        compensate("increment");
        assertStock(2, 2);
    }

    @Test
    void localShortageWaitsWithoutDeductingOrCountingTwice() {
        stock(2, 0);
        assertEquals(6L, claim("1").getFirst());
        assertEquals(6L, claim("1").getFirst());
        assertStock(2, 0);
        assertEquals(1L, redis.opsForZSet().zCard(key + ":wait:1"));
        assertEquals((double) (now + 1500), redis.opsForZSet().score(key + ":wait:1", "claim"));
        assertFalse(redis.hasKey(keys.get(1)));
        assertFalse(redis.hasKey(keys.get(3)));
        stock(1, 1);
        assertEquals(1L, claim("1").getFirst());
        assertFalse(redis.hasKey(key + ":wait:1"));
    }

    @Test
    void frozenStockIsNotSoldOut() {
        stock(0, 0);
        assertEquals(0L, claim("0").getFirst());
        redis.opsForHash().put(key, "transferId", "t");
        assertEquals(6L, claim("0").getFirst());
    }

    @Test
    void invalidBucketOrDisabledActivityDoesNotDeduct() {
        stock(1, 1);
        assertEquals(-1L, claim("2").getFirst());
        redis.opsForHash().put(key, "disabled", "1");
        assertEquals(-1L, claim("1").getFirst());
        assertStock(1, 1);
    }
}
