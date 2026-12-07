package com.locallife.coupon.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.common.merchant.MerchantDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponDetailService {

    private static final String KEY_PREFIX = "coupon:detail:";
    private static final int NEGATIVE_TTL_SECONDS = 30;
    private static final int DETAIL_TTL_SECONDS = 600;
    private static final int DETAIL_JITTER_SECONDS = 180;
    private static final int LOCK_WAIT_MS = 350;
    private static final String MISSING = "MISSING";
    private static final String OFF_SHELF = "OFF_SHELF";
    private static final String AVAILABLE = "AVAILABLE";
    private static final DefaultRedisScript<Long> WRITE_DETAIL = new DefaultRedisScript<>(
            "redis.call('HSET', KEYS[1], 'state', ARGV[1], 'detail', ARGV[2]); "
                    + "return redis.call('EXPIRE', KEYS[1], ARGV[3])", Long.class);

    private final StringRedisTemplate redis;
    private final RedissonClient redisson;
    private final ObjectMapper json;
    private final CouponTemplateMapper templates;
    private final MerchantDirectory merchantDirectory;
    private final CouponDetailIndex index;

    public record Detail(Long id, String state, String title, String merchantName,
                         BigDecimal thresholdAmount, BigDecimal discountAmount,
                         Integer perUserLimit, Integer validDays,
                         LocalDateTime startAt, LocalDateTime endAt) {}

    public Detail detail(long id) {
        if (id <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "无效的优惠券编号");
        }
        try {
            Detail result = readCache(id);
            if (result != null) {
                return visible(result);
            }
            if (index.definitelyMissing(id)) {
                throw notFound();
            }
            Detail loaded = withLock(id, () -> {
                Detail cached = readCache(id);
                return cached != null ? cached : loadAndCache(id);
            }, () -> {
                Detail cached = readCache(id);
                if (cached == null) {
                    throw retry();
                }
                return cached;
            });
            return visible(loaded);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("[券详情] 查询失败 templateId={}", id, e);
            throw retry();
        }
    }

    public <T> T updateAvailability(long id, Supplier<T> update) {
        return withLock(id, () -> {
            // 先失效，再提交更新。回源同样要等这把锁，避免读到旧状态后重新回填。
            redis.delete(key(id));
            return update.get();
        });
    }

    public void afterCreate(long id) {
        try {
            withLock(id, () -> redis.delete(key(id)));
        } catch (RuntimeException e) {
            log.warn("[券详情] 清理建券前的空值失败 templateId={}", id, e);
        }
    }

    private Detail readCache(long id) {
        List<Object> fields = redis.opsForHash().multiGet(key(id), List.of("state", "detail"));
        Object state = fields.getFirst();
        if (MISSING.equals(state) || OFF_SHELF.equals(state)) {
            return marker(id, (String) state);
        }
        if (AVAILABLE.equals(state) && fields.get(1) instanceof String body) {
            try {
                return json.readValue(body, Detail.class);
            } catch (JsonProcessingException e) {
                log.warn("[券详情] 缓存格式异常 templateId={}", id, e);
            }
        }
        return null;
    }

    private Detail loadAndCache(long id) {
        CouponTemplate tpl = templates.selectById(id);
        Detail result;
        if (tpl == null || !Integer.valueOf(2).equals(tpl.getSaleMode())) {
            result = marker(id, MISSING);
        } else if (!Integer.valueOf(1).equals(tpl.getStatus())) {
            result = marker(id, OFF_SHELF);
        } else {
            MerchantDirectory.MerchantSnapshot merchant = tpl.getMerchantId() == null
                    ? null : merchantDirectory.find(tpl.getMerchantId());
            result = new Detail(id, AVAILABLE, tpl.getTitle(), merchant == null ? null : merchant.name(),
                    tpl.getThresholdAmount(), tpl.getDiscountAmount(), tpl.getPerUserLimit(), tpl.getValidDays(),
                    tpl.getStartAt(), tpl.getEndAt());
        }
        try {
            boolean available = AVAILABLE.equals(result.state());
            int ttl = available ? DETAIL_TTL_SECONDS + ThreadLocalRandom.current().nextInt(DETAIL_JITTER_SECONDS + 1)
                    : NEGATIVE_TTL_SECONDS;
            redis.execute(WRITE_DETAIL, List.of(key(id)), result.state(),
                    available ? json.writeValueAsString(result) : "", Integer.toString(ttl));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot cache coupon detail", e);
        }
        return result;
    }

    private <T> T withLock(long id, Supplier<T> operation) {
        return withLock(id, operation, () -> { throw retry(); });
    }

    private <T> T withLock(long id, Supplier<T> operation, Supplier<T> onBusy) {
        RLock lock = redisson.getLock(KEY_PREFIX + "lock:" + id);
        try {
            if (!lock.tryLock(LOCK_WAIT_MS, TimeUnit.MILLISECONDS)) {
                return onBusy.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw retry();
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

    private static String key(long id) {
        return KEY_PREFIX + id;
    }

    private static Detail marker(long id, String state) {
        return new Detail(id, state, null, null, null, null, null, null, null, null);
    }

    private static Detail visible(Detail detail) {
        if (MISSING.equals(detail.state())) {
            throw notFound();
        }
        return detail;
    }

    private static BizException notFound() {
        return new BizException(ResultCode.NOT_FOUND, "秒杀活动不存在");
    }

    private static BizException retry() {
        return new BizException(ResultCode.SYSTEM_ERROR, "活动详情暂时不可用，请稍后再试");
    }
}
