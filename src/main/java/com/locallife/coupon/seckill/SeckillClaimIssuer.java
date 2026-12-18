package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.common.security.AbuseGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 秒杀入口：requestId 幂等、活动时间窗校验、Lua 预扣、MQ 投递和失败收尾的编排。
 * <p>
 * 已有 claim 的读取/回放在 {@link SeckillClaimLookup}，预扣在 {@link SeckillPreDeduct}，
 * 投递与失败补偿在 {@link SeckillClaimDispatcher}。Redis 只是前置闸门，预扣成功不代表一定发券；
 * 真正的终态由 MySQL 的 {@code coupon_claim.uk_claim_id} 竞争决定。缓存缺失后的重放会生成新的
 * attemptId，因此同一次请求的多次预扣可以分别回补，不会动原成功请求的扣减。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillClaimIssuer {

    private final AbuseGuard abuseGuard;
    private final SeckillClaimLookup lookup;
    private final SeckillPreDeduct preDeduct;
    private final SeckillClaimDispatcher dispatcher;
    private final SeckillBalancer balance;

    @Value("${coupon.seckill.enabled:true}")
    private boolean enabled;

    public SeckillStartResult claim(Long userId, Long templateId, String requestId) {
        if (!enabled) {
            throw new BizException(ResultCode.BIZ_ERROR, "秒杀暂未开放");
        }
        CanonicalId claimId = requestId == null || requestId.isBlank()
                ? CanonicalId.generate()
                : CanonicalIds.required(requestId, "requestId");
        SeckillClaimContext context = new SeckillClaimContext(
                claimId, CanonicalId.generate(), userId, templateId);

        SeckillStartResult replayed = lookup.replayCached(context);
        if (replayed != null) {
            return replayed;
        }
        // 缓存 miss 后不再查 DB 终态：抢券回执按 best-effort 处理，最终以用户券列表为准。
        // 取舍见 docs/1300-决策记录/1330-秒杀幂等查询取舍.md。
        abuseGuard.checkCouponSeckill(userId);
        var result = preDeduct.attempt(context);
        for (int round = 0; round < 3 && result.needsTransfer(); round++) {
            balance.request(templateId, userId);
            try {
                Thread.sleep(50L << round);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            result = preDeduct.attempt(context);
        }
        if (result.preDeducted()) balance.afterClaim(templateId, userId, result.bucketRemaining());
        return dispatcher.dispatch(result, context);
    }
}
