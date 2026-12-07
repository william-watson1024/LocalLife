package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀失败后的 Redis 回补与终态收尾。
 * <p>
 * 必须幂等：consumer、看门狗、API 失败补偿都可能对同一个 claim 调它。
 * 只有 DB 的 {@code coupon_claim} 已经落定 FAILED，才允许回补库存/次数；
 * 如果 DB 是 SUCCESS，说明 consumer 赢了终态竞争，绝不能回补（否则 Redis 库存会多 1）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillCompensationService {

    private final StringRedisTemplate redis;
    private final SeckillClaimStore claimStore;
    private final RedisScript<Long> seckillCompensate;

    @Value("${coupon.seckill.claim-ttl-hours:168}")
    private long claimTtlHours;

    public void finishClaim(CouponClaim claim) {
        finishClaim(claim, claim.getClaimId(), claim.getAttemptId());
    }

    /**
     * 按 DB 终态收尾 Redis。
     *
     * @param observedClaimId   本次处理拿到的 claimId（Redis pending / 消息 / 请求参数）。
     * @param observedAttemptId 本次处理拿到的 attemptId；pending member 现在就是它。
     *                          DB 行记录的是真正发券的那次预扣，observed 若不同说明是重复预扣，
     *                          要单独清掉它的 pending/attempt，不能动 DB attempt 的扣减。
     */
    public void finishClaim(CouponClaim claim, String observedClaimId, String observedAttemptId) {
        if (isSuccess(claim)) {
            claimStore.markSuccess(claim);
        } else {
            compensateClaimAttempt(claim);
            claimStore.markFailed(claim);
        }
        clearObservedKeys(claim, observedClaimId, observedAttemptId);
    }

    /**
     * 回补 claim 对应的那次预扣。FAILED 终态必须回补；SUCCESS 不走这里。
     * 旧数据没有 attemptId 时用 claimId 作为 pending member，脚本会退回 claim 状态判断。
     */
    private void compensateClaimAttempt(CouponClaim claim) {
        String attemptId = SeckillClaimStore.pendingId(claim);
        compensateAttempt(new SeckillAttemptCompensation(
                attemptId,
                claim.getClaimId(),
                claim.getUserId(),
                claim.getTemplateId(),
                claim.getFailReason() == null ? "FAILED" : claim.getFailReason(),
                stockMode(claim.getFailReason())));
    }

    /** 定位到具体一次预扣的回补；attempt 状态保证同一次预扣只回补一次。 */
    public void compensateAttempt(SeckillAttemptCompensation compensation) {
        if (compensation.attemptId() == null || compensation.claimId() == null
                || compensation.userId() == null || compensation.templateId() == null) {
            return;
        }
        redis.execute(seckillCompensate,
                List.of(SeckillKeys.coupon(compensation.templateId()),
                        SeckillKeys.users(compensation.templateId()),
                        SeckillKeys.claimRaw(compensation.claimId()),
                        SeckillKeys.pending(compensation.templateId()),
                        SeckillKeys.attemptRaw(compensation.attemptId())),
                String.valueOf(compensation.userId()),
                compensation.attemptId(),
                compensation.claimId(),
                String.valueOf(compensation.templateId()),
                compensation.reason(),
                compensation.stockMode(),
                String.valueOf(TimeUnit.HOURS.toMillis(claimTtlHours)));
    }

    private void clearObservedKeys(CouponClaim claim, String observedClaimId,
                                   String observedAttemptId) {
        String observedPending = observedAttemptId != null ? observedAttemptId : observedClaimId;
        if (observedPending != null && !observedPending.equals(SeckillClaimStore.pendingId(claim))) {
            claimStore.removePending(claim.getTemplateId(), observedPending);
        }
        if (observedAttemptId != null && !observedAttemptId.equals(claim.getAttemptId())) {
            claimStore.deleteAttempt(observedAttemptId);
        }
        if (observedClaimId != null && !observedClaimId.equals(claim.getClaimId())) {
            // 历史/别名残留：报错前可能用另一个大小写建过 claim key
            claimStore.discardClaim(observedClaimId);
            log.warn("[秒杀] 清理别名终态 claimId={} authoritative={}",
                    observedClaimId, claim.getClaimId());
        }
    }

    static String stockMode(String reason) {
        return switch (reason == null ? "" : reason) {
            case "SOLD_OUT", "ENDED", "OFF_SHELF", "NOT_STARTED", "INVALID" -> "zero";
            default -> "increment";
        };
    }

    private static boolean isSuccess(CouponClaim claim) {
        return claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS;
    }
}
