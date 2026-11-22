package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 秒杀消息的消费编排：先落库，再按 DB 终态回写 Redis。
 * <p>
 * 幂等分三层：
 * 1. 同一个 claimId 已经落过 {@code coupon_claim} → 直接按已有结果收尾；
 * 2. 并发重复投递 → {@code uk_claim_id} 冲突，回查已有行；
 * 3. 用户对同一模板的领取次数 → DB 计数校验；超了回滚并置 LIMIT_REACHED。
 * <p>
 * 关键点：consumer 的 SUCCESS 和看门狗/API 失败补偿的 FAILED 抢的是同一个
 * {@code coupon_claim.claim_id} 唯一键。consumer 如果在别人已经写 FAILED 之后才提交，
 * 它的 `INSERT coupon_claim(SUCCESS)` 会撞唯一键并让整笔事务（含 user_coupon 和发行量）
 * 回滚——不会再出现「看门狗判失败，consumer 仍发券」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillClaimService {

    private final SeckillClaimWriter writer;
    private final SeckillTerminalService terminalService;
    private final CouponSeckillService seckillService;

    public void handle(SeckillClaimMessage msg) {
        CouponClaim existing = writer.findByClaimId(msg.claimId());
        if (existing != null) {
            // 看门狗/API 发送失败补偿已经先抢到终态；这条消息不能再发券
            log.info("[秒杀] claim 已有终态，忽略消息 claimId={} status={}",
                    msg.claimId(), existing.getStatus());
            finish(existing, msg.claimId());
            return;
        }

        try {
            CouponClaim claim = writer.persist(msg);
            finish(claim, msg.claimId());
        } catch (PerUserLimitExceededException e) {
            log.info("[秒杀] 用户已达限领 claimId={} userId={} owned={}",
                    msg.claimId(), msg.userId(), e.getOwned());
            // 主事务已回滚（发行量 UPDATE 也回滚）；抢一个 FAILED 终态再收尾
            CouponClaim claim = terminalService.markFailed(msg, "LIMIT_REACHED");
            finish(claim, msg.claimId());
        } catch (DuplicateKeyException e) {
            // 看门狗/API 失败补偿/另一个 consumer 已经先写了终态
            CouponClaim claim = writer.findByClaimId(msg.claimId());
            if (claim == null) throw e;
            finish(claim, msg.claimId());
        }
    }

    private void finish(CouponClaim claim, String observedClaimId) {
        // 只有这里能改 Redis；补偿与否由 DB 终态和 Redis 当前状态决定，天然幂等。
        // observedClaimId 用于清理「DB 行只是大小写不同」时留下的别名 pending/key。
        seckillService.finishClaim(claim, observedClaimId);
    }
}
