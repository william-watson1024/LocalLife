package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.shard.ShardRule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀预扣：活动时间窗校验 + Lua 原子预扣（库存/限领/pending），并组装投递消息。
 * <p>
 * Redis 只是前置闸门，预扣成功不代表一定发券；真正的终态由 MySQL 的
 * {@code coupon_claim.uk_claim_id} 竞争决定。脚本返回 -1（活动缓存缺失）时按 DB 重建一次再预扣，
 * 保证消息与预扣使用同一份活动快照。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillPreDeduct {

    private final StringRedisTemplate redis;
    private final SeckillMetaStore metaStore;
    private final RedisScript<List<Object>> seckillClaim;

    @Value("${coupon.seckill.claim-ttl-hours:168}")
    private long claimTtlHours;

    SeckillPreDeductResult attempt(SeckillClaimContext context) {
        SeckillMeta meta = requireActiveMeta(context.templateId());
        long now = System.currentTimeMillis();
        if (!meta.started(now)) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动未开始");
        }
        if (meta.ended(now)) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动已结束");
        }
        return preDeduct(context, meta, now);
    }

    private SeckillMeta requireActiveMeta(Long templateId) {
        SeckillMeta meta;
        try {
            meta = metaStore.readMeta(templateId, true);
        } catch (RuntimeException e) {
            log.warn("[秒杀] 读取活动缓存失败 templateId={}", templateId, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        }
        if (meta == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架");
        }
        return meta;
    }

    private SeckillPreDeductResult preDeduct(SeckillClaimContext context, SeckillMeta meta, long now) {
        long[] values = runClaim(context, meta, now);
        if (values[0] != -1) {
            return result(context, meta, now, values);
        }
        // 只重建仍上架的模板，消息和预扣使用同一份活动快照。
        SeckillMeta rebuilt;
        try {
            rebuilt = metaStore.readMeta(context.templateId(), true);
        } catch (RuntimeException e) {
            // 与首次读取保持同一异常契约：底层故障统一翻译成“秒杀暂不可用”
            log.warn("[秒杀] 重建活动缓存失败 templateId={}", context.templateId(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        }
        if (rebuilt == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架");
        }
        long retryNow = System.currentTimeMillis();
        return result(context, rebuilt, retryNow, runClaim(context, rebuilt, retryNow));
    }

    private SeckillPreDeductResult result(SeckillClaimContext context, SeckillMeta meta,
                                          long now, long[] values) {
        return new SeckillPreDeductResult(values, meta, now, buildMessage(context, meta, now, values));
    }

    private long[] runClaim(SeckillClaimContext context, SeckillMeta meta, long now) {
        long activityExpire = meta.endAt() > 0
                ? meta.endAt() : now + TimeUnit.DAYS.toMillis(7);
        try {
            List<Object> raw = redis.execute(seckillClaim,
                    List.of(SeckillKeys.coupon(context.templateId()),
                            SeckillKeys.users(context.templateId()),
                            SeckillKeys.claim(context.claimId()),
                            SeckillKeys.pending(context.templateId()),
                            SeckillKeys.attempt(context.attemptId())),
                    String.valueOf(context.userId()),
                    String.valueOf(now),
                    context.claimId().value(),
                    String.valueOf(context.templateId()),
                    String.valueOf(TimeUnit.HOURS.toMillis(Math.max(1, claimTtlHours))),
                    String.valueOf(activityExpire),
                    context.attemptId().value(),
                    String.valueOf(ShardRule.physicalShard(ShardRule.logicalShard(context.userId()))
                            / ShardRule.TABLES_PER_SCHEMA));
            if (raw == null || raw.size() < 3) {
                throw new IllegalStateException("秒杀脚本未返回结果");
            }
            return raw.stream().limit(4).mapToLong(SeckillRedisCodec::asLong).toArray();
        } catch (RuntimeException e) {
            log.warn("[秒杀] Lua 预扣失败 templateId={} claimId={}",
                    context.templateId(), context.claimId(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        }
    }

    private static SeckillClaimMessage buildMessage(SeckillClaimContext context, SeckillMeta meta,
                                                    long now, long[] values) {
        // validDays 与 expireAt 必须用同一个快照：下限 1 天，避免消息里两个有效期字段互相矛盾
        int validDays = Math.max(1, meta.validDays());
        return new SeckillClaimMessage(
                context.claimId().value(), context.attemptId().value(), context.userId(),
                context.templateId(), now,
                now + TimeUnit.DAYS.toMillis(validDays),
                (int) values[2], meta.perUserLimit(), meta.merchantId(),
                meta.thresholdAmount(), meta.discountAmount(), validDays);
    }
}
