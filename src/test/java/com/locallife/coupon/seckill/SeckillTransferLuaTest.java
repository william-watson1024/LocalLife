package com.locallife.coupon.seckill;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "ll.transfer.redis", matches = "[0-9]+")
class SeckillTransferLuaTest {
    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private final String key = "test:" + UUID.randomUUID();

    @BeforeAll static void connect() {
        factory = new LettuceConnectionFactory("127.0.0.1", Integer.getInteger("ll.transfer.redis"));
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
    }

    @AfterAll static void close() { factory.destroy(); }
    @AfterEach void clear() { redis.delete(List.of(key, key + ":wait:0")); }

    private String run(String action, int amount) {
        var resource = new ClassPathResource("lua/seckill_transfer.lua");
        assertTrue(resource.exists(), "缺少调拨脚本");
        var script = new DefaultRedisScript<String>();
        script.setLocation(resource);
        script.setResultType(String.class);
        return redis.execute(script, List.of(key), action, "1", "tx", "" + amount,
                "v1", "100", "10", "1000");
    }

    private void init(int stock) {
        redis.opsForHash().putAll(key, Map.of("stock:0","0","stock:1",""+stock,
                "stock",""+stock,"epoch","v1"));
        for (int i = 0; i < 7; i++) redis.opsForZSet().add(key+":wait:0","c"+i,2000);
        redis.opsForZSet().add(key+":wait:0","expired",999);
    }

    @ParameterizedTest
    @CsvSource({"20,7","3,3","500,250","0,0"})
    void planOnlyUsesAvailableStock(int stock, int expected) {
        init(stock);
        assertEquals(expected + "|v1", run("plan", 0));
    }

    @Test void adapterPlansFreezesAndSettlesRealBucket() {
        long template = Math.abs(UUID.randomUUID().getMostSignificantBits());
        String coupon = SeckillKeys.coupon(template);
        try {
            redis.opsForHash().putAll(coupon, Map.of("stock:0","0","stock:1","500",
                    "stock","500","epoch","v1"));
            var adapter = new SeckillTransferStock(redis);
            var plan = adapter.plan(template, 1);
            assertNotNull(plan);
            assertEquals(250, plan.transfer().amount());
            assertTrue(adapter.freeze(plan.transfer(), plan.epoch()));
            assertNull(adapter.plan(template, 1));
            adapter.settle(plan.transfer(),true);
            assertEquals("250", redis.opsForHash().get(coupon,"stock:0"));
        } finally {
            redis.delete(coupon);
        }
    }

    @Test void freezeThenConfirmOnce() {
        init(20);
        assertEquals("0", run("freeze", 21));
        assertEquals("1", run("freeze", 7));
        assertEquals("1", run("freeze", 7));
        assertEquals("13", redis.opsForHash().get(key,"stock"));
        assertEquals("7", redis.opsForHash().get(key,"frozen:1"));
        run("confirm", 7);
        run("confirm", 7);
        assertEquals("v1", redis.opsForHash().get(key,"epoch"), "调拨不应使在途预扣的回补失效");
        assertEquals("7", redis.opsForHash().get(key,"stock:0"));
        assertEquals("20", redis.opsForHash().get(key,"stock"));
        assertEquals("0", run("freeze", 7));
    }

    @Test void cancelFencesLateFreezeEvenBeforeFirstReservation() {
        init(20);
        run("cancel", 7);
        assertEquals("0", run("freeze", 7));
        assertEquals("20", redis.opsForHash().get(key,"stock"));
    }

    @Test void cancelRestoresOnlyOnce() {
        init(20);
        run("freeze", 7);
        run("cancel", 7);
        run("cancel", 7);
        assertEquals("20", redis.opsForHash().get(key,"stock:1"));
        assertFalse(redis.opsForHash().hasKey(key,"transferId"));
    }
}
