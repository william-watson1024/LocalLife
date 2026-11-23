package com.locallife.coupon.job;

import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 券过期任务：把「未使用且已过期」的券从 0 推进到 3。
 * <p>
 * 只碰 {@code status = 0}。被订单锁住的券（1）不归它管——那张券要么随支付变成 2，
 * 要么在关单时由 {@code OrderService.releaseCoupon} 判过期后落到 3。
 * 在这里动锁定的券，会让「券已过期」和「订单还能付钱」同时成立。
 * <p>
 * 多实例并发跑也安全：UPDATE 的 WHERE 里带状态位，每一行只会被匹配一次，
 * 不需要抢占、也不需要分布式锁。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.expire.enabled", havingValue = "true", matchIfMissing = true)
public class CouponExpireJob {

    private final UserCouponMapper userCouponMapper;

    @Value("${coupon.expire.batch-size:200}")
    private int batchSize;

    @Value("${coupon.expire.max-rounds:20}")
    private int maxRounds;

    @Scheduled(fixedDelayString = "${coupon.expire.interval-ms:60000}",
            initialDelayString = "${coupon.expire.initial-delay-ms:30000}")
    public void scheduled() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("[券过期任务] 本轮异常", e);
        }
    }

    /** 跑一轮，返回置为已过期的条数。抽成 public 是为了测试和手工触发能直接调。 */
    public int runOnce() {
        int total = 0;
        for (int round = 0; round < maxRounds; round++) {
            List<UserCoupon> candidates = userCouponMapper.findExpired(batchSize);
            int affected = 0;
            for (UserCoupon coupon : candidates) {
                affected += userCouponMapper.expire(coupon.getUserId(), coupon.getId());
            }
            total += affected;
            if (candidates.size() < batchSize || affected == 0) {
                break;
            }
        }
        if (total > 0) {
            log.info("[券过期任务] 置为已过期 {} 张", total);
        }
        return total;
    }
}
