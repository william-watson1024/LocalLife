package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 秒杀消息的消费编排：先落库，再按 DB 终态回写 Redis。
 * <p>
 * 幂等分四层：
 * 1. 同一个 claimId 已经落过 {@code coupon_claim} → 按已有结果收尾；
 * 2. 同一 claimId 的另一次 attempt（缓存缺失后的重放）→ 只回补这次 attempt；
 * 3. 并发重复投递 → {@code uk_claim_id} 冲突，回查已有行；
 * 4. 用户对同一模板的领取次数 → DB 计数校验；超了回滚并置 LIMIT_REACHED。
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
    private final SeckillCompensationService compensationService;

    public void handle(SeckillClaimMessage msg) {
        CouponClaim existing = writer.findByClaimId(msg.userId(), msg.claimId());
        if (existing != null) {
            // 看门狗/API 发送失败补偿已经先抢到终态；这条消息不能再发券
            log.info("[秒杀] claim 已有终态，忽略消息 claimId={} status={} attempt={}",
                    msg.claimId(), existing.getStatus(), msg.attemptId());
            compensateIfDuplicate(existing, msg);
            finish(existing, msg);
            return;
        }

        try {
            CouponClaim claim = writer.persist(msg);
            finish(claim, msg);
        } catch (PerUserLimitExceededException e) {
            log.info("[秒杀] 用户已达限领 claimId={} userId={} owned={}",
                    msg.claimId(), msg.userId(), e.getOwned());
            // 主事务已回滚（发行量 UPDATE 也回滚）；抢一个 FAILED 终态再收尾
            CouponClaim claim = terminalService.markFailed(msg, "LIMIT_REACHED");
            compensateIfDuplicate(claim, msg);
            finish(claim, msg);
        } catch (DuplicateKeyException e) {
            // 看门狗/API 失败补偿/另一个 consumer 已经先写了终态
            CouponClaim claim = writer.findByClaimId(msg.userId(), msg.claimId());
            if (claim == null) throw e;
            compensateIfDuplicate(claim, msg);
            finish(claim, msg);
        }
    }

    /**
     * 只有「消息 attempt」和「DB 行 attempt」不同才是重复预扣，才回补这次 attempt。
     * 两者相同说明是原成功请求的重投，绝不能回补。
     */
    private void compensateIfDuplicate(CouponClaim claim, SeckillClaimMessage msg) {
        if (msg.attemptId() == null || msg.attemptId().isBlank()) {
            return;
        }
        if (msg.attemptId().equals(claim.getAttemptId())) {
            return;
        }
        compensationService.compensateAttempt(new SeckillAttemptCompensation(
                msg.attemptId(), msg.claimId(), msg.userId(), msg.templateId(),
                "DUPLICATE", "increment"));
    }

    private void finish(CouponClaim claim, SeckillClaimMessage msg) {
        // 只有这里能改 Redis；补偿与否由 DB 终态和 attempt 状态决定，天然幂等
        compensationService.finishClaim(claim, msg.claimId(), msg.attemptId());
    }
}
