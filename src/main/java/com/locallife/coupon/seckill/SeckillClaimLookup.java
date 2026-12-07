package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.mapper.CouponClaimMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 已有 claim 的读取、绑定校验与按 DB 终态回放。
 * <p>
 * 缓存缺失不代表是新请求：先按 claimId 查 MySQL 终态，再决定是否接受；
 * 预扣之后才发现 DB 已有行时，也要把这次多余预扣单独回补，再按 DB 结果返回。
 * 这样同一 requestId 在任何时刻都能拿到原来的 SUCCESS/FAILED，不会重复发券。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillClaimLookup {

    private final SeckillClaimStore claimStore;
    private final CouponClaimMapper claimMapper;
    private final SeckillCompensationService compensationService;
    private final SeckillMetaStore metaStore;

    /** 缓存里已有 claim 就按它回放；没有返回 null。 */
    SeckillStartResult replayCached(SeckillClaimContext context) {
        SeckillClaimState state;
        try {
            state = claimStore.readClaim(context.claimId().value());
        } catch (RuntimeException e) {
            log.warn("[秒杀] 读取 claim 失败 claimId={}", context.claimId().value(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        }
        return state == null ? null : replay(state, context);
    }

    /** 缓存缺失但 MySQL 已有终态就按原结果返回；没有返回 null。 */
    SeckillStartResult replayDbTerminal(SeckillClaimContext context) {
        CouponClaim claim;
        try {
            claim = claimMapper.selectByClaimId(context.userId(), context.claimId().value());
        } catch (RuntimeException e) {
            log.warn("[秒杀] 入口查 claim 终态失败 claimId={}", context.claimId().value(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        }
        return claim == null ? null : replayTerminal(claim, context.claimId().value(), context);
    }

    /** Lua 返回“已在队列中”时按缓存/DB 回放；两边都没有视为服务异常。 */
    SeckillStartResult replayQueued(SeckillClaimContext context) {
        SeckillClaimState state = claimStore.readClaim(context.claimId().value());
        if (state != null) {
            return replay(state, context);
        }
        throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
    }

    /**
     * 预扣后才发现的 DB 终态：这次 Lua 不是新 claim，必须把刚扣的库存/次数还回去，
     * 再用 DB 行修正 Redis，并按 DB 结果返回；没有 DB 行返回 null（继续投递）。
     */
    SeckillStartResult resolveExistingAfterPreDeduct(SeckillClaimContext context) {
        CouponClaim existing;
        try {
            existing = claimMapper.selectByClaimId(context.userId(), context.claimId().value());
        } catch (RuntimeException e) {
            log.error("[秒杀] 预扣后查 DB 终态失败，撤销本次预扣 claimId={}",
                    context.claimId().value(), e);
            compensationService.compensateAttempt(attemptCompensation(context, "DUP_CHECK_FAILED"));
            throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        }
        if (existing == null) {
            return null;
        }
        // 只有 DB 行记录的那次预扣是有效预扣；本次 attempt 是缓存缺失后的新预扣，单独回补
        if (existing.getAttemptId() == null
                || !context.attemptId().value().equals(existing.getAttemptId())) {
            compensationService.compensateAttempt(attemptCompensation(context, "DUPLICATE"));
        }
        compensationService.finishClaim(existing, context.claimId().value(),
                context.attemptId().value());
        checkBinding(existing.getUserId(), existing.getTemplateId(),
                context.userId(), context.templateId());
        boolean success = existing.getStatus() != null
                && existing.getStatus() == CouponClaim.SUCCESS;
        return new SeckillStartResult(existing.getClaimId(), success
                ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                existing.getTemplateId(), existing.getUserCouponId(), existing.getFailReason(),
                metaStore.currentStock(context.templateId()));
    }

    /** MQ 发送失败但终态竞争赢成 SUCCESS 时的返回（剩余库存取当前快照）。 */
    SeckillStartResult successResult(CouponClaim claim, SeckillClaimContext context) {
        return new SeckillStartResult(claim.getClaimId(), CouponSeckillService.SUCCESS,
                claim.getTemplateId(), claim.getUserCouponId(), null,
                metaStore.currentStock(context.templateId()));
    }

    private SeckillStartResult replay(SeckillClaimState state, SeckillClaimContext context) {
        checkBinding(state.userId(), state.templateId(), context.userId(), context.templateId());
        // Redis 可能停在 QUEUED/FAILED（例如一次重放覆盖了 claim hash）；MySQL 终态优先
        if (!CouponSeckillService.SUCCESS.equals(state.status())) {
            CouponClaim db = claimMapper.selectByClaimId(context.userId(), state.claimId());
            if (db != null) {
                checkBinding(db.getUserId(), db.getTemplateId(),
                        context.userId(), context.templateId());
                boolean duplicateAttempt = state.attemptId() != null
                        && !state.attemptId().equals(db.getAttemptId());
                if (duplicateAttempt) {
                    compensationService.compensateAttempt(new SeckillAttemptCompensation(
                            state.attemptId(), state.claimId(), state.userId(),
                            state.templateId(), "DUPLICATE", "increment"));
                }
                compensationService.finishClaim(db, state.claimId(), state.attemptId());
                return resultOf(db, null);
            }
        }
        return new SeckillStartResult(state.claimId(), state.status(), state.templateId(),
                state.userCouponId(), state.reason(), null);
    }

    /** 缓存缺失但 MySQL 已有终态：不再看活动状态/库存/限领，直接按原结果收尾。 */
    private SeckillStartResult replayTerminal(CouponClaim claim, String claimId,
                                              SeckillClaimContext context) {
        checkBinding(claim.getUserId(), claim.getTemplateId(),
                context.userId(), context.templateId());
        compensationService.finishClaim(claim, claimId, claim.getAttemptId());
        boolean success = claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS;
        return new SeckillStartResult(claim.getClaimId(), success
                ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                claim.getTemplateId(), claim.getUserCouponId(), claim.getFailReason(),
                metaStore.currentStock(claim.getTemplateId() == null
                        ? context.templateId() : claim.getTemplateId()));
    }

    private static SeckillStartResult resultOf(CouponClaim claim, Long remaining) {
        boolean success = claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS;
        return new SeckillStartResult(claim.getClaimId(), success
                ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                claim.getTemplateId(), claim.getUserCouponId(), claim.getFailReason(), remaining);
    }

    static void checkBinding(Long claimUserId, Long claimTemplateId,
                             Long userId, Long templateId) {
        if (!userId.equals(claimUserId)) {
            throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
        }
        if (claimTemplateId != null && !claimTemplateId.equals(templateId)) {
            throw new BizException(ResultCode.PARAM_ERROR, "requestId 已用于其他券");
        }
    }

    static SeckillAttemptCompensation attemptCompensation(SeckillClaimContext context, String reason) {
        return new SeckillAttemptCompensation(context.attemptId().value(), context.claimId().value(),
                context.userId(), context.templateId(), reason, "increment");
    }
}
