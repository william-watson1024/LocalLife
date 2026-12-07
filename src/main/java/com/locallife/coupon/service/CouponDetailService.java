package com.locallife.coupon.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

/**
 * 券详情查询：读缓存 → 布隆过滤 → 加锁回源，以及上下架时的缓存失效。
 * <p>
 * 缓存读写在 {@link CouponDetailCache}，分布式锁在 {@link CouponDetailLock}，
 * 这里只编排流程与对外可见性：负缓存对外表现为 404，回源失败表现为可重试错误。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponDetailService {

    private final CouponDetailCache cache;
    private final CouponDetailLock lock;
    private final CouponDetailIndex index;

    public CouponDetail detail(long id) {
        if (id <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "无效的优惠券编号");
        }
        try {
            CouponDetail result = cache.read(id);
            if (result != null) {
                return visible(result);
            }
            if (index.definitelyMissing(id)) {
                throw CouponDetailErrors.notFound();
            }
            CouponDetail loaded = lock.withLock(id, () -> {
                CouponDetail cached = cache.read(id);
                return cached != null ? cached : cache.loadAndCache(id);
            }, () -> {
                CouponDetail cached = cache.read(id);
                if (cached == null) {
                    throw CouponDetailErrors.retry();
                }
                return cached;
            });
            return visible(loaded);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("[券详情] 查询失败 templateId={}", id, e);
            throw CouponDetailErrors.retry();
        }
    }

    public <T> T updateAvailability(long id, Supplier<T> update) {
        return lock.withLock(id, () -> {
            // 先失效，再提交更新。回源同样要等这把锁，避免读到旧状态后重新回填。
            cache.invalidate(id);
            return update.get();
        });
    }

    public void afterCreate(long id) {
        try {
            lock.withLock(id, () -> {
                cache.invalidate(id);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("[券详情] 清理建券前的空值失败 templateId={}", id, e);
        }
    }

    /** 负缓存命中（券不存在）对外统一 404；下架券仍返回详情，由前端展示不可用。 */
    private static CouponDetail visible(CouponDetail detail) {
        if (CouponDetailCache.MISSING.equals(detail.state())) {
            throw CouponDetailErrors.notFound();
        }
        return detail;
    }
}
