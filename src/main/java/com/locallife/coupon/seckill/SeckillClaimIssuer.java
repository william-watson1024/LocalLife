package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.common.security.AbuseGuard;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.mapper.CouponClaimMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀预扣编排：requestId 幂等、活动时间窗校验、Lua 预扣、MQ 投递和失败收尾。
 * <p>
 * Redis 只是前置闸门，预扣成功不代表一定发券；真正的终态由 MySQL 的
 * {@code coupon_claim.uk_claim_id} 竞争决定。缓存缺失后的重放会生成新的 attemptId，
 * 因此同一次请求的多次预扣可以分别回补，不会动原成功请求的扣减。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillClaimIssuer {

    private static final String UNAVAILABLE = "秒杀服务暂不可用，请稍后再试";

    private final StringRedisTemplate redis;
    private final CouponClaimMapper claimMapper;
    private final AbuseGuard abuseGuard;
    private final SeckillClaimPublisher publisher;
    private final SeckillTerminalService terminalService;
    private final SeckillMetaStore metaStore;
    private final SeckillClaimStore claimStore;
    private final SeckillCompensationService compensationService;
    @SuppressWarnings("rawtypes")
    private final RedisScript<List> seckillClaim;

    @Value("${coupon.seckill.enabled:true}")
    private boolean enabled;
    @Value("${coupon.seckill.claim-ttl-hours:168}")
    private long claimTtlHours;

    public SeckillStartResult claim(Long userId, Long templateId, String requestId) {
        if (!enabled) {
            throw new BizException(ResultCode.BIZ_ERROR, "秒杀暂未开放");
        }
        CanonicalId claimId = requestId == null || requestId.isBlank()
                ? CanonicalId.generate()
                : CanonicalIds.required(requestId, "requestId");
        SeckillClaimState cached = findCachedClaim(claimId);
        if (cached != null) {
            return replay(cached, userId, templateId);
        }
        // 缓存缺失不代表是新请求：先按 claimId 查 MySQL 终态，再决定是否接受。
        // 这样即使已经领满/售罄/下架，同一 requestId 仍返回原来的 SUCCESS/FAILED，
        // 不会在业务校验处被 1000 挡住，也不会再预扣。
        CouponClaim dbTerminal = findDbTerminal(userId, claimId);
        if (dbTerminal != null) {
            return replayTerminal(dbTerminal, claimId.value(), userId, templateId);
        }
        abuseGuard.checkCouponSeckill(userId);
        return issue(new ClaimContext(claimId, CanonicalId.generate(), userId, templateId));
    }

    private SeckillClaimState findCachedClaim(CanonicalId claimId) {
        try {
            return claimStore.readClaim(claimId.value());
        } catch (RuntimeException e) {
            log.warn("[秒杀] 读取 claim 失败 claimId={}", claimId.value(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
        }
    }

    private CouponClaim findDbTerminal(Long userId, CanonicalId claimId) {
        try {
            return claimMapper.selectByClaimId(userId, claimId.value());
        } catch (RuntimeException e) {
            log.warn("[秒杀] 入口查 claim 终态失败 claimId={}", claimId.value(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
        }
    }

    private SeckillStartResult issue(ClaimContext context) {
        SeckillMeta meta = requireActiveMeta(context.templateId());
        long now = System.currentTimeMillis();
        if (!meta.started(now)) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动未开始");
        }
        if (meta.ended(now)) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动已结束");
        }
        return resolvePreDeduct(preDeduct(context, meta, now), context);
    }

    private SeckillMeta requireActiveMeta(Long templateId) {
        SeckillMeta meta;
        try {
            meta = metaStore.readMeta(templateId, true);
        } catch (RuntimeException e) {
            log.warn("[秒杀] 读取活动缓存失败 templateId={}", templateId, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
        }
        if (meta == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架");
        }
        return meta;
    }

    private PreDeductResult preDeduct(ClaimContext context, SeckillMeta meta, long now) {
        long[] values = runClaim(new ClaimAttempt(context, meta, now));
        if (values[0] != -1) {
            return new PreDeductResult(values, meta, now);
        }
        // 只重建仍上架的模板，消息和预扣使用同一份活动快照。
        SeckillMeta rebuilt = metaStore.readMeta(context.templateId(), true);
        if (rebuilt == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架");
        }
        long retryNow = System.currentTimeMillis();
        long[] retried = runClaim(new ClaimAttempt(context, rebuilt, retryNow));
        return new PreDeductResult(retried, rebuilt, retryNow);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private long[] runClaim(ClaimAttempt attempt) {
        ClaimContext context = attempt.context();
        SeckillMeta meta = attempt.meta();
        long activityExpire = meta.endAt() > 0
                ? meta.endAt() : attempt.now() + TimeUnit.DAYS.toMillis(7);
        try {
            List<?> raw = redis.execute(seckillClaim,
                    List.of(SeckillKeys.coupon(context.templateId()),
                            SeckillKeys.users(context.templateId()),
                            SeckillKeys.claim(context.claimId()),
                            SeckillKeys.pending(context.templateId()),
                            SeckillKeys.attempt(context.attemptId())),
                    String.valueOf(context.userId()),
                    String.valueOf(attempt.now()),
                    context.claimId().value(),
                    String.valueOf(context.templateId()),
                    String.valueOf(TimeUnit.HOURS.toMillis(claimTtlHours)),
                    String.valueOf(activityExpire),
                    context.attemptId().value());
            if (raw == null || raw.size() < 3) {
                throw new IllegalStateException("秒杀脚本未返回结果");
            }
            return new long[]{SeckillRedisCodec.asLong(raw.get(0)),
                    SeckillRedisCodec.asLong(raw.get(1)),
                    SeckillRedisCodec.asLong(raw.get(2))};
        } catch (RuntimeException e) {
            log.warn("[秒杀] Lua 预扣失败 templateId={} claimId={}",
                    context.templateId(), context.claimId(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
        }
    }

    private SeckillStartResult resolvePreDeduct(PreDeductResult preDeduct, ClaimContext context) {
        int code = (int) preDeduct.values()[0];
        if (code == 1) {
            return handlePreDeducted(preDeduct, context);
        }
        if (code == 5) {
            return replayQueued(context);
        }
        throw claimRejected(code, preDeduct.meta());
    }

    private static BizException claimRejected(int code, SeckillMeta meta) {
        return switch (code) {
            case 3 -> new BizException(ResultCode.BIZ_ERROR, "活动未开始");
            case 4 -> new BizException(ResultCode.BIZ_ERROR, "活动已结束");
            case 0 -> new BizException(ResultCode.BIZ_ERROR, "该券已抢完");
            case 2 -> new BizException(ResultCode.BIZ_ERROR,
                    "最多领取 " + meta.perUserLimit() + " 张");
            default -> new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
        };
    }

    private SeckillStartResult replayQueued(ClaimContext context) {
        SeckillClaimState state = claimStore.readClaim(context.claimId().value());
        if (state != null) {
            return replay(state, context.userId(), context.templateId());
        }
        throw new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
    }

    private SeckillStartResult handlePreDeducted(PreDeductResult preDeduct, ClaimContext context) {
        CouponClaim dbClaim;
        try {
            dbClaim = claimMapper.selectByClaimId(context.userId(), context.claimId().value());
        } catch (RuntimeException e) {
            log.error("[秒杀] 预扣后查 DB 终态失败，撤销本次预扣 claimId={}",
                    context.claimId().value(), e);
            compensationService.compensateAttempt(attemptCompensation(context, "DUP_CHECK_FAILED"));
            throw new BizException(ResultCode.SYSTEM_ERROR, UNAVAILABLE);
        }
        if (dbClaim != null) {
            return resolveExistingAfterPreDeduct(dbClaim, context);
        }
        SeckillClaimMessage message = buildMessage(context, preDeduct);
        return enqueue(context, message, preDeduct.values()[1]);
    }

    private SeckillStartResult enqueue(ClaimContext context, SeckillClaimMessage message,
                                       long remaining) {
        try {
            publisher.send(message);
            return new SeckillStartResult(context.claimId().value(), CouponSeckillService.QUEUED,
                    context.templateId(), null, null, remaining);
        } catch (RuntimeException e) {
            log.warn("[秒杀] MQ 发送失败，先竞争终态 templateId={} claimId={}",
                    context.templateId(), context.claimId().value(), e);
            CouponClaim claim = markSendFailed(message, context);
            if (!context.attemptId().value().equals(claim.getAttemptId())) {
                compensationService.compensateAttempt(attemptCompensation(context, "DUPLICATE"));
            }
            compensationService.finishClaim(claim, context.claimId().value(),
                    context.attemptId().value());
            checkClaimBinding(claim.getUserId(), claim.getTemplateId(),
                    context.userId(), context.templateId());
            if (claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS) {
                return new SeckillStartResult(claim.getClaimId(), CouponSeckillService.SUCCESS,
                        claim.getTemplateId(), claim.getUserCouponId(), null,
                        metaStore.currentStock(context.templateId()));
            }
            throw new BizException(ResultCode.SYSTEM_ERROR, "抢购失败，请稍后重试");
        }
    }

    private CouponClaim markSendFailed(SeckillClaimMessage message, ClaimContext context) {
        try {
            return terminalService.markFailed(message, "SEND_FAILED");
        } catch (RuntimeException terminalFailure) {
            // 连终态都写不了：保留 QUEUED/pending，让看门狗和 consumer 去裁决；
            // 此时绝不能单方面回补 Redis，否则迟到消息落库后会多发。
            log.error("[秒杀] 发送失败后无法写终态，保留 QUEUED claimId={}",
                    context.claimId().value(), terminalFailure);
            throw new BizException(ResultCode.SYSTEM_ERROR, "抢购失败，请稍后重试");
        }
    }

    /**
     * 预扣后才发现的 DB 终态：这次 Lua 不是新 claim，必须把刚扣的库存/次数还回去，
     * 再用 DB 行修正 Redis，并按 DB 结果返回。
     */
    private SeckillStartResult resolveExistingAfterPreDeduct(CouponClaim existing, ClaimContext context) {
        // 只有 DB 行记录的那次预扣是有效预扣；本次 attempt 是缓存缺失后的新预扣，单独回补
        if (existing.getAttemptId() == null
                || !context.attemptId().value().equals(existing.getAttemptId())) {
            compensationService.compensateAttempt(attemptCompensation(context, "DUPLICATE"));
        }
        compensationService.finishClaim(existing, context.claimId().value(),
                context.attemptId().value());
        checkClaimBinding(existing.getUserId(), existing.getTemplateId(),
                context.userId(), context.templateId());
        boolean success = existing.getStatus() != null
                && existing.getStatus() == CouponClaim.SUCCESS;
        return new SeckillStartResult(existing.getClaimId(), success
                ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                existing.getTemplateId(), existing.getUserCouponId(), existing.getFailReason(),
                metaStore.currentStock(context.templateId()));
    }

    private SeckillStartResult replay(SeckillClaimState state, Long userId, Long templateId) {
        checkClaimBinding(state.userId(), state.templateId(), userId, templateId);
        // Redis 可能停在 QUEUED/FAILED（例如一次重放覆盖了 claim hash）；MySQL 终态优先
        if (!CouponSeckillService.SUCCESS.equals(state.status())) {
            CouponClaim db = claimMapper.selectByClaimId(userId, state.claimId());
            if (db != null) {
                checkClaimBinding(db.getUserId(), db.getTemplateId(), userId, templateId);
                boolean duplicateAttempt = state.attemptId() != null
                        && !state.attemptId().equals(db.getAttemptId());
                if (duplicateAttempt) {
                    compensationService.compensateAttempt(new SeckillAttemptCompensation(
                            state.attemptId(), state.claimId(), state.userId(),
                            state.templateId(), "DUPLICATE", "increment"));
                }
                compensationService.finishClaim(db, state.claimId(), state.attemptId());
                boolean success = db.getStatus() != null
                        && db.getStatus() == CouponClaim.SUCCESS;
                return new SeckillStartResult(db.getClaimId(), success
                        ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                        db.getTemplateId(), db.getUserCouponId(), db.getFailReason(), null);
            }
        }
        return new SeckillStartResult(state.claimId(), state.status(), state.templateId(),
                state.userCouponId(), state.reason(), null);
    }

    /** 缓存缺失但 MySQL 已有终态：不再看活动状态/库存/限领，直接按原结果收尾。 */
    private SeckillStartResult replayTerminal(CouponClaim claim, String claimId,
                                              Long userId, Long templateId) {
        checkClaimBinding(claim.getUserId(), claim.getTemplateId(), userId, templateId);
        compensationService.finishClaim(claim, claimId, claim.getAttemptId());
        boolean success = claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS;
        return new SeckillStartResult(claim.getClaimId(), success
                ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                claim.getTemplateId(), claim.getUserCouponId(), claim.getFailReason(),
                metaStore.currentStock(claim.getTemplateId() == null
                        ? templateId : claim.getTemplateId()));
    }

    private static void checkClaimBinding(Long claimUserId, Long claimTemplateId,
                                          Long userId, Long templateId) {
        if (!userId.equals(claimUserId)) {
            throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
        }
        if (claimTemplateId != null && !claimTemplateId.equals(templateId)) {
            throw new BizException(ResultCode.PARAM_ERROR, "requestId 已用于其他券");
        }
    }

    private static SeckillClaimMessage buildMessage(ClaimContext context, PreDeductResult preDeduct) {
        SeckillMeta meta = preDeduct.meta();
        return new SeckillClaimMessage(
                context.claimId().value(), context.attemptId().value(), context.userId(),
                context.templateId(), preDeduct.now(),
                preDeduct.now() + TimeUnit.DAYS.toMillis(Math.max(1, meta.validDays())),
                (int) preDeduct.values()[2], meta.perUserLimit(), meta.merchantId(),
                meta.thresholdAmount(), meta.discountAmount(), meta.validDays());
    }

    private static SeckillAttemptCompensation attemptCompensation(ClaimContext context,
                                                                  String reason) {
        return new SeckillAttemptCompensation(context.attemptId().value(), context.claimId().value(),
                context.userId(), context.templateId(), reason, "increment");
    }

    private record ClaimContext(CanonicalId claimId, CanonicalId attemptId,
                                Long userId, Long templateId) {}

    private record ClaimAttempt(ClaimContext context, SeckillMeta meta, long now) {}

    private record PreDeductResult(long[] values, SeckillMeta meta, long now) {}
}
