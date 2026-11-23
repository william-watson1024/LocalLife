package com.locallife.coupon.service;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.LongCodec;
import org.redisson.client.codec.StringCodec;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponDetailIndex {

    private static final String PREFIX = "coupon:detail:bloom:";
    private static final long READY_MARKER = 0L;
    private static final Duration FILTER_TTL = Duration.ofHours(1);
    private static final Duration POINTER_TTL = FILTER_TTL.minusMinutes(1);

    private final CouponTemplateMapper mapper;
    private final TransactionTemplate transactions;
    private final RedissonClient redisson;

    /** AUTO_INCREMENT 分配与快照共用一行锁，避免漏掉同一水位内晚提交的新券。 */
    public void insertFlash(CouponTemplate template) {
        transactions.executeWithoutResult(status -> {
            lockPublications();
            mapper.insert(template);
        });
    }

    public boolean definitelyMissing(long id) {
        try {
            Coverage coverage = readCoverage();
            if (coverage == null || id > coverage.maxId()) {
                return false;
            }
            RBloomFilter<Long> filter = filter(coverage.generation());
            // 版本发布后只读。若其 Redis 位图丢失，标记也随之丢失。
            return !filter.contains(id) && filter.contains(READY_MARKER);
        } catch (RuntimeException e) {
            log.debug("[券详情] 布隆查询异常，本次使用受控回源", e);
            return false;
        }
    }

    @Scheduled(initialDelayString = "${coupon.detail.bloom-initial-delay-ms:10000}",
            fixedDelayString = "${coupon.detail.bloom-refresh-ms:60000}")
    public void refresh() {
        try {
            RLock lock = redisson.getLock(PREFIX + "refresh");
            if (!lock.tryLock()) {
                return;
            }
            try {
                refreshCoverage();
            } finally {
                lock.unlock();
            }
        } catch (RuntimeException e) {
            log.warn("[券详情] 布隆索引刷新失败", e);
        }
    }

    private void refreshCoverage() {
        Coverage current = readCoverage();
        if (current != null && current.maxId() >= mapper.maxFlashId()
                && pointer().remainTimeToLive() > Duration.ofMinutes(2).toMillis()
                && isPresent(current)) {
            return;
        }

        Snapshot snapshot = transactions.execute(status -> {
            lockPublications();
            long maxId = mapper.maxFlashId();
            return new Snapshot(maxId, mapper.flashIdsThrough(maxId));
        });

        String generation = UUID.randomUUID().toString();
        RBloomFilter<Long> filter = filter(generation);
        if (!filter.tryInit(Math.max(100, snapshot.ids().size() + 1L), 0.01)) {
            throw new IllegalStateException("New coupon Bloom filter already exists");
        }
        filter.add(READY_MARKER);
        filter.expire(FILTER_TTL);
        List<Long> ids = snapshot.ids();
        int batchSize = 1_000;
        for (int offset = 0; offset < ids.size(); offset += batchSize) {
            filter.add(ids.subList(offset, Math.min(offset + batchSize, ids.size())));
        }
        pointer().set(generation + ":" + snapshot.maxId(), POINTER_TTL);
    }

    private boolean isPresent(Coverage coverage) {
        try {
            return filter(coverage.generation()).contains(READY_MARKER);
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private void lockPublications() {
        if (mapper.lockDetailIndex() == null) {
            throw new IllegalStateException("coupon_detail_index row is missing");
        }
    }

    private Coverage readCoverage() {
        String value = pointer().get();
        if (value == null) {
            return null;
        }
        int separator = value.indexOf(':');
        return new Coverage(value.substring(0, separator), Long.parseLong(value.substring(separator + 1)));
    }

    private RBucket<String> pointer() {
        return redisson.getBucket(PREFIX + "current", StringCodec.INSTANCE);
    }

    private RBloomFilter<Long> filter(String generation) {
        return redisson.getBloomFilter(PREFIX + generation, LongCodec.INSTANCE);
    }

    private record Coverage(String generation, long maxId) {}
    private record Snapshot(long maxId, List<Long> ids) {}
}
