package com.locallife.coupon.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 券详情的 Redis 快照：状态标记 + 详情 JSON 的读写与失效。
 * <p>
 * 缓存里存“缺失/下架”两种负缓存，避免不存在的券反复打库；可用券带抖动 TTL，
 * 防止同一时刻批量过期后一起回源。这里只做存取，不参与锁与可见性判断。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponDetailCache {

    static final String MISSING = "MISSING";
    static final String OFF_SHELF = "OFF_SHELF";
    static final String AVAILABLE = "AVAILABLE";

    private static final String KEY_PREFIX = "coupon:detail:";
    private static final int NEGATIVE_TTL_SECONDS = 30;
    private static final int DETAIL_TTL_SECONDS = 600;
    private static final int DETAIL_JITTER_SECONDS = 180;
    private static final DefaultRedisScript<Long> WRITE_DETAIL = new DefaultRedisScript<>(
            "redis.call('HSET', KEYS[1], 'state', ARGV[1], 'detail', ARGV[2]); "
                    + "return redis.call('EXPIRE', KEYS[1], ARGV[3])", Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final CouponTemplateMapper templates;
    private final MerchantDirectory merchantDirectory;

    /** 读缓存；未命中返回 null，负缓存返回带状态标记的占位详情。 */
    CouponDetail read(long id) {
        List<Object> fields = redis.opsForHash().multiGet(key(id), List.of("state", "detail"));
        Object state = fields.getFirst();
        if (MISSING.equals(state) || OFF_SHELF.equals(state)) {
            return marker(id, (String) state);
        }
        if (AVAILABLE.equals(state) && fields.get(1) instanceof String body) {
            try {
                return json.readValue(body, CouponDetail.class);
            } catch (JsonProcessingException e) {
                log.warn("[券详情] 缓存格式异常 templateId={}", id, e);
            }
        }
        return null;
    }

    /** 回源 DB 并写回缓存；不可用的券写短 TTL 的负缓存。 */
    CouponDetail loadAndCache(long id) {
        CouponTemplate tpl = templates.selectById(id);
        CouponDetail result;
        if (tpl == null || !Integer.valueOf(2).equals(tpl.getSaleMode())) {
            result = marker(id, MISSING);
        } else if (!Integer.valueOf(1).equals(tpl.getStatus())) {
            result = marker(id, OFF_SHELF);
        } else {
            MerchantDirectory.MerchantSnapshot merchant = tpl.getMerchantId() == null
                    ? null : merchantDirectory.find(tpl.getMerchantId());
            result = new CouponDetail(id, AVAILABLE, tpl.getTitle(),
                    merchant == null ? null : merchant.name(),
                    tpl.getThresholdAmount(), tpl.getDiscountAmount(), tpl.getPerUserLimit(),
                    tpl.getValidDays(), tpl.getStartAt(), tpl.getEndAt());
        }
        try {
            boolean available = AVAILABLE.equals(result.state());
            int ttl = available
                    ? DETAIL_TTL_SECONDS + ThreadLocalRandom.current().nextInt(DETAIL_JITTER_SECONDS + 1)
                    : NEGATIVE_TTL_SECONDS;
            redis.execute(WRITE_DETAIL, List.of(key(id)), result.state(),
                    available ? json.writeValueAsString(result) : "", Integer.toString(ttl));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot cache coupon detail", e);
        }
        return result;
    }

    /** 失效一页缓存；建券/上下架时先失效再提交，避免旧状态被回填。 */
    void invalidate(long id) {
        redis.delete(key(id));
    }

    static String key(long id) {
        return KEY_PREFIX + id;
    }

    private static CouponDetail marker(long id, String state) {
        return new CouponDetail(id, state, null, null, null, null, null, null, null, null);
    }
}
