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
        // 缓存缺失不代表是新请求：先按 claimId 查 MySQL 终态，再决定是否接受。
        // 这样即使已经领满/售罄/下架，同一 requestId 仍返回原来的 SUCCESS/FAILED，
        // 不会在业务校验处被 1000 挡住，也不会再预扣。
        replayed = lookup.replayDbTerminal(context);
        if (replayed != null) {
            return replayed;
        }
        abuseGuard.checkCouponSeckill(userId);
        return dispatcher.dispatch(preDeduct.attempt(context), context);
    }
}
