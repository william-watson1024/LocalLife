package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 秒杀终态的竞争入口。
 * <p>
 * 看门狗、API 的 MQ 发送失败补偿、consumer 的落库，三方都可能给同一个 claim 写终态。
 * 它们不靠 Redis 状态互斥，而是都去抢 {@code coupon_claim.claim_id} 唯一键：
 * 抢到的人决定最终结果，没抢到的人回查已存在的行，只能按对方的结果收尾。
 * <p>
 * 这样避免「看门狗先回补 Redis，consumer 随后仍落库发券」：consumer 的
 * `INSERT coupon_claim(SUCCESS)` 会撞唯一键并回滚整笔事务（含 user_coupon 和发行量）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillTerminalService {

    private final SeckillClaimWriter claimWriter;

    public CouponClaim markFailed(SeckillClaimMessage msg, String reason) {
        return markFailed(msg.claimId(), msg.attemptId(), msg.userId(), msg.templateId(),
                Math.max(1, msg.claimCount()), reason);
    }

    public CouponClaim markFailed(String claimId, String attemptId, Long userId, Long templateId,
                                  int claimCount, String reason) {
        try {
            return claimWriter.markFailed(claimId, attemptId, userId, templateId, claimCount, reason);
        } catch (DuplicateKeyException e) {
            // 另一个线程（consumer/看门狗/另一次 API 失败）先写成了终态
            CouponClaim existing = claimWriter.findByClaimId(userId, claimId);
            if (existing == null) {
                // 唯一键冲突但查不到，说明是别的问题；交给 MQ 重试/上层处理
                throw e;
            }
            log.info("[秒杀终态] 已有 claim 先落库，按已有结果收尾 claimId={} status={}",
                    claimId, existing.getStatus());
            return existing;
        }
    }
}
