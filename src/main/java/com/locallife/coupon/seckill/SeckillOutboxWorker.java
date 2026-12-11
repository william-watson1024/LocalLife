package com.locallife.coupon.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.coupon.entity.CouponClaim;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 每个 stream 一个虚拟线程阻塞 XREADGROUP；有消息才醒，不轮询。
 * 处理成功后 XACK + XDEL；失败不 ACK，留给 pending/重启恢复。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillOutboxWorker {

    private static final String PAYLOAD = "payload";

    private final SeckillClaimOutbox outbox;
    private final SeckillBatchWriter writer;
    private final SeckillCompensationService compensationService;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    @Value("${coupon.seckill.outbox.batch-size:100}")
    private int batchSize;
    @Value("${coupon.seckill.outbox.block-ms:1000}")
    private long blockMs;

    private final AtomicBoolean running = new AtomicBoolean(true);
    private final ConcurrentHashMap<String, Thread> workers = new ConcurrentHashMap<>();
    private final Semaphore dbPermits = new Semaphore(8);
    private ExecutorService finishPool;
    private Thread manager;

    @PostConstruct
    void start() {
        if (!outbox.enabled()) {
            return;
        }
        finishPool = Executors.newFixedThreadPool(8, runnable -> {
            Thread thread = new Thread(runnable, "seckill-stream-finish");
            thread.setDaemon(true);
            return thread;
        });
        manager = new Thread(this::manage, "seckill-stream-manager");
        manager.setDaemon(true);
        manager.start();
    }

    private void manage() {
        while (running.get()) {
            try {
                Set<String> keys = outbox.activeStreams();
                for (String key : keys) {
                    workers.computeIfAbsent(key, this::startWorker);
                }
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.error("[秒杀 stream] 发现 stream 失败", e);
            }
        }
    }

    private Thread startWorker(String key) {
        return Thread.ofVirtual().name("seckill-stream-" + key).start(() -> consume(key));
    }

    private void consume(String key) {
        int shard = shardOf(key);
        String consumer = outbox.consumer(shard);
        while (running.get()) {
            try {
                outbox.ensureGroup(key);
                List<MapRecord<String, Object, Object>> records = readPending(key, consumer);
                if (records.isEmpty()) {
                    records = readNew(key, consumer);
                }
                if (!records.isEmpty()) {
                    process(key, records);
                }
            } catch (RuntimeException e) {
                log.error("[秒杀 stream] 消费失败 key={}", key, e);
                sleep(200);
            }
        }
    }

    private List<MapRecord<String, Object, Object>> readPending(String key, String consumer) {
        return redis.opsForStream().read(
                Consumer.from(outbox.group(), consumer),
                StreamReadOptions.empty().count(batchSize),
                StreamOffset.create(key, ReadOffset.from("0")));
    }

    private List<MapRecord<String, Object, Object>> readNew(String key, String consumer) {
        return redis.opsForStream().read(
                Consumer.from(outbox.group(), consumer),
                StreamReadOptions.empty().count(batchSize).block(Duration.ofMillis(blockMs)),
                StreamOffset.create(key, ReadOffset.lastConsumed()));
    }

    private void process(String key, List<MapRecord<String, Object, Object>> records) {
        List<SeckillClaimMessage> messages = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> record : records) {
            Object raw = record.getValue().get(PAYLOAD);
            if (raw == null) {
                continue;
            }
            try {
                messages.add(objectMapper.readValue(String.valueOf(raw), SeckillClaimMessage.class));
            } catch (Exception e) {
                log.warn("[秒杀 stream] 消息解析失败 key={} id={}", key, record.getId(), e);
            }
        }
        if (messages.isEmpty()) {
            ack(key, records);
            return;
        }
        dbPermits.acquireUninterruptibly();
        try {
            long templateId = templateOf(key);
            int shard = shardOf(key);
            List<CouponClaim> claims = writer.persist(
                    new SeckillClaimBatch(templateId, shard, messages));
            finish(claims, messages);
            ack(key, records);
        } finally {
            dbPermits.release();
        }
    }

    private void finish(List<CouponClaim> claims, List<SeckillClaimMessage> messages) {
        if (claims.size() != messages.size()) {
            throw new IllegalStateException("批量 writer 返回数量不一致");
        }
        List<CompletableFuture<Void>> futures = new ArrayList<>(claims.size());
        for (int i = 0; i < claims.size(); i++) {
            CouponClaim claim = claims.get(i);
            SeckillClaimMessage message = messages.get(i);
            futures.add(CompletableFuture.runAsync(() -> compensationService.finishClaim(
                    claim, message.claimId(), message.attemptId()), finishPool));
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
    }

    private void ack(String key, List<MapRecord<String, Object, Object>> records) {
        if (records.isEmpty()) {
            return;
        }
        RecordId[] ids = records.stream().map(MapRecord::getId).toArray(RecordId[]::new);
        redis.opsForStream().acknowledge(key, outbox.group(), ids);
        redis.opsForStream().delete(key, ids);
    }

    private static long templateOf(String key) {
        String[] parts = key.split(":");
        return Long.parseLong(parts[parts.length - 2]);
    }

    private static int shardOf(String key) {
        String[] parts = key.split(":");
        return Integer.parseInt(parts[parts.length - 1]);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    void stop() {
        running.set(false);
        if (manager != null) {
            manager.interrupt();
        }
        if (finishPool != null) {
            finishPool.shutdown();
        }
    }
}
