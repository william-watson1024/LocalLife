package com.locallife.coupon.seckill;

import com.locallife.common.id.CanonicalId;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.SeckillBucketMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀活动在 Redis 里的快照存取。
 * <p>
 * 负责预热/下架清理/按需重建活动 key，以及库存快照与对账脚本。
 * 活动 key 只是高并发下的前置闸门，真正的权威仍是 MySQL；
 * miss 时可以按模板懒加载，对账任务按两个分库的实际余额校正。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SeckillMetaStore {

    private final StringRedisTemplate redis;
    private final CouponTemplateMapper templateMapper;
    private final SeckillBucketMapper buckets;
    private final SeckillTransferLedger ledger;
    private final RedisScript<Long> seckillInit;
    private final RedisScript<Long> seckillReconcile;

    @Value("${coupon.seckill.stock-ttl-padding-hours:24}")
    private long stockTtlPaddingHours;

    /** 把模板的库存、时间窗、限领和券快照写进 Redis；force 用于重新上架时恢复领取。 */
    public void prepare(CouponTemplate tpl, boolean force) {
        if (!isActiveFlash(tpl)) return;

        Long id = tpl.getId();
        List<String> keys = List.of(SeckillKeys.coupon(id), SeckillKeys.users(id), SeckillKeys.pending(id));
        String token = CanonicalId.generate().value();
        Long state = redis.execute(seckillInit, keys, "begin", token, force ? "1" : "0");
        if (Long.valueOf(0).equals(state)) return;
        if (!Long.valueOf(1).equals(state)) throw new IllegalStateException("秒杀库存仍有在途请求或正在重建");
        try {
            initialize(tpl, keys, token);
        } catch (RuntimeException e) {
            redis.execute(seckillInit, keys, "abort", token);
            throw e;
        }
    }

    private void initialize(CouponTemplate tpl, List<String> keys, String token) {
        // Redis 整键丢失时仍以持久化的调拨流水为准，避免加载转出转入之间的临时余额。
        if (ledger.active(tpl.getId())) throw new IllegalStateException("秒杀库存仍有在途调拨");
        long start = millis(tpl.getStartAt());
        long end = millis(tpl.getEndAt());
        long expireAt = Math.max(System.currentTimeMillis(), end) + TimeUnit.HOURS.toMillis(stockTtlPaddingHours);
        int total = nvl(tpl.getTotalCount());
        long first = balance(tpl, 0, total - total / 2);
        long second = balance(tpl, 1, total / 2);
        Long result = redis.execute(seckillInit, keys,
                String.valueOf(first),
                String.valueOf(start),
                String.valueOf(end),
                String.valueOf(total),
                String.valueOf(limit(tpl)),
                tpl.getMerchantId() == null ? "" : String.valueOf(tpl.getMerchantId()),
                amount(tpl.getThresholdAmount()),
                amount(tpl.getDiscountAmount()),
                String.valueOf(nvl(tpl.getValidDays())),
                String.valueOf(expireAt),
                token, String.valueOf(second));
        if (!Long.valueOf(1).equals(result)) throw new IllegalStateException("重建期间秒杀库存已变化");
    }

    private long balance(CouponTemplate tpl, int bucket, int initialQuota) {
        long id = tpl.getId();
        Long value = buckets.available(id, bucket);
        if (value == null && nvl(tpl.getIssuedCount()) == 0) {
            buckets.init(id, bucket, initialQuota);
            value = buckets.available(id, bucket);
        }
        if (value == null || value < 0) throw new IllegalStateException("秒杀库存桶缺失或异常，请核对迁移");
        return value;
    }

    /** 下架时保留调拨中的快照，其余删除；用户已领次数保留，重新上架后仍然限领。 */
    public void evict(Long templateId) {
        try {
            redis.execute(seckillInit, List.of(SeckillKeys.coupon(templateId)), "evict");
        } catch (RuntimeException e) {
            log.warn("[秒杀] 清理活动缓存失败 templateId={}", templateId, e);
        }
    }

    /** 读活动快照；miss 时按需从 DB 重建。返回 null 表示不是可抢的秒杀券。 */
    public SeckillMeta readMeta(Long templateId, boolean prepareOnMiss) {
        Map<Object, Object> map = redis.opsForHash().entries(SeckillKeys.coupon(templateId));
        if (!map.containsKey("epoch") || map.containsKey("disabled")) {
            if (!prepareOnMiss) return null;
            CouponTemplate tpl = templateMapper.selectById(templateId);
            if (tpl == null || !isFlash(tpl) || tpl.getStatus() == null || tpl.getStatus() != 1) {
                return null;
            }
            prepare(tpl, true);
            map = redis.opsForHash().entries(SeckillKeys.coupon(templateId));
            if (!map.containsKey("epoch") || map.containsKey("disabled")) return null;
        }
        return parseMeta(templateId, map);
    }

    public Long currentStock(Long templateId) {
        Object value = redis.opsForHash().get(SeckillKeys.coupon(templateId), "stock");
        return value == null ? null : SeckillRedisCodec.parseLong(value);
    }

    public StockSnapshot stockSnapshot(Long templateId) {
        List<Object> fields = redis.opsForHash().multiGet(
                SeckillKeys.coupon(templateId), List.of("stock", "stockRevision"));
        Long stock = SeckillRedisCodec.parseLong(fields.get(0));
        if (stock == null) return null;
        Object revision = fields.get(1);
        return new StockSnapshot(stock, revision == null ? "" : String.valueOf(revision));
    }

    public boolean reconcileStockAtomic(Long templateId, StockSnapshot snapshot) {
        if (ledger.active(templateId)) return false;
        Long first = buckets.available(templateId, 0);
        Long second = buckets.available(templateId, 1);
        if (first == null || second == null || first < 0 || second < 0) return false;
        Long result = redis.execute(seckillReconcile,
                List.of(SeckillKeys.coupon(templateId), SeckillKeys.pending(templateId)),
                String.valueOf(first), snapshot.revision(), CanonicalId.generate().value(), String.valueOf(second));
        return Long.valueOf(1).equals(result);
    }

    private SeckillMeta parseMeta(Long templateId, Map<Object, Object> map) {
        return new SeckillMeta(
                templateId,
                SeckillRedisCodec.value(map, "stock"),
                SeckillRedisCodec.value(map, "start"),
                SeckillRedisCodec.value(map, "end"),
                (int) SeckillRedisCodec.value(map, "total"),
                (int) Math.max(1, SeckillRedisCodec.value(map, "perUserLimit")),
                SeckillRedisCodec.parseLong(map.get("merchantId")),
                SeckillRedisCodec.decimal(map.get("thresholdAmount")),
                SeckillRedisCodec.decimal(map.get("discountAmount")),
                (int) Math.max(1, SeckillRedisCodec.value(map, "validDays")));
    }

    private static long millis(LocalDateTime time) {
        return time == null ? 0 : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static int limit(CouponTemplate tpl) {
        Integer value = tpl.getPerUserLimit();
        return value == null || value < 1 ? 1 : value;
    }

    private static String amount(BigDecimal value) {
        return value == null ? "0.00" : value.toPlainString();
    }

    private static boolean isFlash(CouponTemplate tpl) {
        return Integer.valueOf(2).equals(tpl.getSaleMode());
    }

    private static boolean isActiveFlash(CouponTemplate tpl) {
        return tpl != null && tpl.getId() != null && isFlash(tpl)
                && Integer.valueOf(1).equals(tpl.getStatus());
    }

    /** 对账用的库存版本快照；revision 与 Lua 写入的 stockRevision 对应。 */
    public record StockSnapshot(long stock, String revision) {}
}
