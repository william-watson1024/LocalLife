package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 秒杀消息的消费编排：先落库，再回写 Redis。
 * <p>
 * 幂等分三层：
 * 1. 同一个 claimId 已经落过 {@code coupon_claim} → 直接按已有结果收尾；
 * 2. 并发重复投递 → {@code uk_claim_id} 冲突，回查已有行；
 * 3. 用户对同一模板的领取次数 → DB 计数校验；超了回滚并置 LIMIT_REACHED。
 * 落库成功后才写 Redis；写 Redis 失败会抛异常让 RocketMQ 重投，重投走第 1 层。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillClaimService {

    private final SeckillClaimWriter writer;
    private final CouponSeckillService seckillService;

    public void handle(SeckillClaimMessage msg) {
        CouponClaim existing = writer.findByClaimId(msg.claimId());
        if (existing != null) {
            finish(existing);
            return;
        }

        try {
            CouponClaim claim = writer.persist(msg);
            finish(claim);
        } catch (PerUserLimitExceededException e) {
            log.info("[秒杀] 用户已达限领 claimId={} userId={} owned={}",
                    msg.claimId(), msg.userId(), e.getOwned());
            // 主事务已回滚（发行量 UPDATE 也回滚），这里另起事务落失败记录，再回补 Redis
            CouponClaim claim = writer.markFailed(msg, "LIMIT_REACHED");
            seckillService.compensate(msg.templateId(), msg.userId(), msg.claimId(),
                    "LIMIT_REACHED", "increment");
            seckillService.markFailed(claim);
        } catch (DuplicateKeyException e) {
            CouponClaim claim = writer.findByClaimId(msg.claimId());
            if (claim == null) throw e;
            finish(claim);
        }
    }

    private void finish(CouponClaim claim) {
        if (claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS) {
            seckillService.markSuccess(claim);
            return;
        }
        // 失败：如果 Redis 还是 QUEUED（提交后、补偿前进程挂了），补一次库存/次数
        seckillService.compensateIfQueued(claim);
        seckillService.markFailed(claim);
    }

    /** 看门狗查到 DB 已有终态时，直接按最终状态补齐 Redis。 */
    public void finishExisting(CouponClaim claim) {
        finish(claim);
    }
}
