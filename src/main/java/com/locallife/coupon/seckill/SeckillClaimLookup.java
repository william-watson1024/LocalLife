package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.mapper.CouponClaimMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 已有 claim 的读取、绑定校验与回放。
 * <p>
 * 秒杀入口缓存 miss 时不再回查 MySQL 终态，抢券回执按 best-effort 处理，最终以
 * 用户券列表为准；缓存命中但状态不是 SUCCESS 时仍以 DB 终态优先。
 * 取舍见 docs/1300-决策记录/1330-秒杀幂等查询取舍.md。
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

    /** Lua 返回“已在队列中”时按缓存/DB 回放；两边都没有视为服务异常。 */
    SeckillStartResult replayQueued(SeckillClaimContext context) {
        SeckillClaimState state = claimStore.readClaim(context.claimId().value());
        if (state != null) {
            return replay(state, context);
        }
        throw new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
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
