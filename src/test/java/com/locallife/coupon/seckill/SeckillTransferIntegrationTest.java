package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.SeckillBucketMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** 只在一次性实例运行，测试库需预先建好分片表，并在测试类路径提供独立连接。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:shardingsphere:classpath:sharding-bucket-qa.yaml",
    "spring.data.redis.port=${ll.transfer.redis}",
    "coupon.seckill.topic=ll-seckill-bucket-qa",
    "coupon.seckill.consumer-group=ll-bucket-qa-claim",
    "coupon.seckill.transfer.group=ll-bucket-qa-transfer",
    "coupon.seckill.transfer.recovery-ms=60000"
})
@EnabledIfSystemProperty(named = "ll.transfer.integration", matches = "true")
class SeckillTransferIntegrationTest {
    @Autowired SeckillTransferLedger ledger;
    @Autowired SeckillTransferFlow flow;
    @Autowired SeckillTransferStock stock;
    @Autowired SeckillBucketMapper buckets;
    @Autowired StringRedisTemplate redis;
    @Autowired CouponSeckillService service;
    @Autowired JdbcTemplate sql;
    @Autowired SeckillIssuedProjection projection;

    @Test void emptyBucketCanClaimSevenWhileOtherBucketIssuesThirteen() throws Exception {
        long id = UUID.randomUUID().getMostSignificantBits() >>> 1;
        sql.update("INSERT INTO coupon_template(id,title,total_count,discount_amount,sale_mode,end_at) " +
                "VALUES (?, 'bucket-e2e',20,1,2,DATE_ADD(NOW(), INTERVAL 1 DAY))", id);
        buckets.init(id, 0, 0);
        buckets.init(id, 1, 20);
        assertEquals(20, service.readMeta(id, true).stock());
        var users = new LinkedHashMap<Long, String>();
        for (int i = 0; i < 20; i++) {
            long user = 640000L + i * 64L + (i < 13 ? 32 : 0);
            users.put(user, UUID.randomUUID().toString());
        }
        try (var executor = Executors.newFixedThreadPool(7)) {
            var tasks = new ArrayList<Future<?>>();
            users.forEach((user, claim) -> {
                if (user % 64 == 32) service.claim(user, id, claim);
                else tasks.add(executor.submit(() -> service.claim(user, id, claim)));
            });
            for (var task : tasks) task.get();
        }
        await().atMost(Duration.ofSeconds(15)).until(() -> users.entrySet().stream()
                .allMatch(e -> "SUCCESS".equals(service.status(e.getKey(), e.getValue()).status())));
        assertEquals(7L, buckets.issued(id, 0));
        assertEquals(13L, buckets.issued(id, 1));
        assertEquals(0, service.readMeta(id, false).stock());
        projection.refresh();
        assertEquals(20, sql.queryForObject(
                "SELECT issued_count FROM coupon_template WHERE id=?", Integer.class, id));
    }

    @Test void sevenWaitersAndThirteenInFlight() {
        long id = Math.abs(UUID.randomUUID().getMostSignificantBits() >>> 1);
        String key = SeckillKeys.coupon(id);
        String waiting = key + ":wait:0";
        try {
            buckets.init(id, 0, 0);
            buckets.init(id, 1, 20);
            redis.opsForHash().putAll(key, Map.of("stock:0", "0", "stock:1", "7", "stock", "7", "epoch", "v1"));
            for (int i = 0; i < 7; i++) redis.opsForZSet().add(waiting, "c" + i, System.currentTimeMillis() + 15000);
            var plan = stock.plan(id, 1);
            assertNotNull(plan);
            var t = plan.transfer();
            assertEquals(7, t.amount());
            flow.start(t, plan.epoch());
            assertEquals(1, buckets.deduct(id, 1, 13));
            await().atMost(Duration.ofSeconds(12)).until(() -> !ledger.active(id));
            assertEquals("DONE", ledger.find(t.transferId(), 1).status());
            flow.receive("1:" + t.transferId());
            ledger.credit(new SeckillTransfer(t.transferId(), id, 1, 7, "DEBITED"));
            assertEquals("7", redis.opsForHash().get(key, "stock:0"));
            assertEquals(7L, buckets.available(id, 0));
            assertEquals(0L, buckets.available(id, 1));
            assertEquals(0, buckets.deduct(id, 0, 8));
            assertEquals(1, buckets.deduct(id, 0, 7));
            assertEquals(20L, buckets.issued(id, 0) + buckets.issued(id, 1));
        } finally {
            redis.delete(List.of(key, waiting));
        }
    }
}
