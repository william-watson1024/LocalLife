package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 预扣成功后的落地方向：直接投递 MQ。
 * <p>
 * 预扣成功后不再回查 claim 终态；DB 冲突由 consumer 的 {@code uk_claim_id} 兜底。
 * 投递失败时先在 MySQL 竞争终态（SEND_FAILED）：赢了就回补这次预扣并把结果返回给用户；
 * 连终态都写不了则保留 QUEUED 交给看门狗，绝不能单方面回补 Redis。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillClaimDispatcher {

    private final SeckillClaimPublisher publisher;
    private final SeckillTerminalService terminalService;
    private final SeckillCompensationService compensationService;
    private final SeckillClaimLookup lookup;

    SeckillStartResult dispatch(SeckillPreDeductResult preDeduct, SeckillClaimContext context) {
        if (preDeduct.preDeducted()) {
            // 预扣成功后不再回查 claim 终态：直接发 MQ，冲突交给 consumer 的
            // uk_claim_id 与补偿处理。取舍见 docs/1300-决策记录/1330-秒杀幂等查询取舍.md。
            return enqueue(context, preDeduct.message(), preDeduct.remaining());
        }
        if (preDeduct.alreadyQueued()) {
            return lookup.replayQueued(context);
        }
        throw preDeduct.rejection();
    }

    private SeckillStartResult enqueue(SeckillClaimContext context, SeckillClaimMessage message,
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
                compensationService.compensateAttempt(
                        SeckillClaimLookup.attemptCompensation(context, "DUPLICATE"));
            }
            compensationService.finishClaim(claim, context.claimId().value(),
                    context.attemptId().value());
            SeckillClaimLookup.checkBinding(claim.getUserId(), claim.getTemplateId(),
                    context.userId(), context.templateId());
            if (claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS) {
                return lookup.successResult(claim, context);
            }
            throw new BizException(ResultCode.SYSTEM_ERROR, "抢购失败，请稍后重试");
        }
    }

    private CouponClaim markSendFailed(SeckillClaimMessage message, SeckillClaimContext context) {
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
}
