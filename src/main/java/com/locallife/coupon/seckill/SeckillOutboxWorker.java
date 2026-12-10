package com.locallife.coupon.seckill;

import com.locallife.common.shard.ShardRule;
import com.locallife.coupon.entity.CouponClaim;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Outbox worker：每个 shard 一批，最多 50 条，一次模板扣减、批量插库。
 * 单模板串行处理，保证同一模板同一时刻只有一个 writer。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillOutboxWorker {

    private final SeckillClaimOutbox outbox;
    private final SeckillBatchWriter writer;
    private final SeckillCompensationService compensationService;

    @Value("${coupon.seckill.outbox.batch-size:50}")
    private int batchSize;
    @Value("${coupon.seckill.outbox.scan-interval-ms:5}")
    private long scanIntervalMs;

    private final AtomicBoolean running = new AtomicBoolean(true);
    private ExecutorService finishPool;
    private Thread worker;

    @PostConstruct
    void start() {
        if (!outbox.enabled()) {
            return;
        }
        finishPool = Executors.newFixedThreadPool(8, runnable -> {
            Thread thread = new Thread(runnable, "seckill-outbox-finish");
            thread.setDaemon(true);
            return thread;
        });
        worker = new Thread(this::loop, "seckill-outbox-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void loop() {
        while (running.get()) {
            boolean worked = false;
            try {
                Set<String> templates = outbox.activeTemplates();
                for (String template : templates) {
                    worked |= drainTemplate(Long.valueOf(template));
                }
            } catch (RuntimeException e) {
                log.error("[秒杀 outbox] 扫描失败", e);
                sleep(500);
            }
            if (!worked) {
                sleep(scanIntervalMs);
            }
        }
    }

    private boolean drainTemplate(Long templateId) {
        boolean worked = false;
        for (int shard = 0; shard < ShardRule.PHYSICAL_SHARDS; shard++) {
            String key = outbox.key(templateId, shard);
            List<SeckillClaimMessage> messages = outbox.read(key, batchSize);
            if (messages.isEmpty()) {
                continue;
            }
            worked = true;
            try {
                List<CouponClaim> claims = writer.persist(
                        new SeckillClaimBatch(templateId, shard, messages));
                finish(claims, messages);
                outbox.trim(key, claims.size());
            } catch (RuntimeException e) {
                log.error("[秒杀 outbox] 批量落库失败 template={} shard={} size={}",
                        templateId, shard, messages.size(), e);
                return true;
            }
        }
        return worked;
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
        if (worker != null) {
            worker.interrupt();
        }
        if (finishPool != null) {
            finishPool.shutdown();
        }
    }
}
