package com.locallife.coupon.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 券详情的分布式互斥：同一张券的回源、失效与上下架串行执行。
 * <p>
 * 等待超过 {@value #LOCK_WAIT_MS}ms 视为“忙”，由调用方决定是抛重试错误还是走兜底；
 * 拿到锁后不设 lease，交给 Redisson 看门狗续期，避免长事务把锁提前放掉。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponDetailLock {

    private static final String KEY_PREFIX = "coupon:detail:";
    private static final int LOCK_WAIT_MS = 350;

    private final RedissonClient redisson;

    public <T> T withLock(long id, Supplier<T> operation) {
        return withLock(id, operation, () -> {
            throw CouponDetailErrors.retry();
        });
    }

    public <T> T withLock(long id, Supplier<T> operation, Supplier<T> onBusy) {
        RLock lock = redisson.getLock(KEY_PREFIX + "lock:" + id);
        try {
            if (!lock.tryLock(LOCK_WAIT_MS, TimeUnit.MILLISECONDS)) {
                return onBusy.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw CouponDetailErrors.retry();
        }
        try {
            return operation.get();
        } finally {
            try {
                lock.unlock();
            } catch (RuntimeException e) {
                log.warn("[券详情] 释放锁失败 templateId={}", id, e);
            }
        }
    }
}
