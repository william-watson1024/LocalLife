package com.locallife.coupon.seckill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.shard.ShardRule;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.event.CouponIssuedEvent;
import com.locallife.coupon.mapper.CouponClaimMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀消息的 MySQL 落库。
 * <p>
 * 一个 claim 的「扣发行量 + 数用户已领 + 插 user_coupon + 写 coupon_claim」放在同一个事务里：
 * <ul>
 *   <li>发行量 UPDATE 锁住当前用户所属数据库的库存桶；</li>
 *   <li>用户限领用当前读计数（READ_COMMITTED），RR 快照会漏掉并发已提交的券；</li>
 *   <li>任何一步失败整笔回滚，不会出现「扣了库存没发券」或「发了券没扣库存」。</li>
 * </ul>
 * 幂等由 {@code coupon_claim.uk_claim_id} 兜底；同一个消息重投时先查这张表，不走后面。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillClaimWriter {

    private final SeckillBatchTemplateService templateService;
    private final UserCouponMapper userCouponMapper;
    private final CouponClaimMapper claimMapper;
    private final ApplicationEventPublisher events;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CouponClaim persist(SeckillClaimMessage msg) {
        CouponClaim existing = claimMapper.selectByClaimId(msg.userId(), msg.claimId());
        if (existing != null) {
            return existing;
        }

        CouponTemplate tpl = templateService.find(msg.templateId());
        String rejectReason = rejectReason(tpl);
        if (rejectReason != null) {
            return insertFailed(msg, rejectReason);
        }
        int shard = ShardRule.physicalShard(ShardRule.logicalShard(msg.userId()));
        if (!templateService.deduct(tpl.getId(), shard / ShardRule.TABLES_PER_SCHEMA, 1)) {
            return insertFailed(msg, "SOLD_OUT");
        }

        int limit = limitOf(tpl);
        Long owned = countOwned(msg);
        if (owned != null && owned >= limit) {
            throw new PerUserLimitExceededException(owned.intValue());
        }
        return issue(msg, tpl, owned);
    }

    /**
     * 把一次 claim 抢成失败终态。必须 REQUIRES_NEW：主事务可能已经回滚。
     * <p>
     * 这是看门狗、API 发送失败补偿和 consumer 三方竞争终态的唯一入口：
     * 谁先把 {@code coupon_claim.claim_id} 插进去，谁就是最终结果。并发插入由
     * {@code uk_claim_id} 挡住；调用方 {@link SeckillTerminalService} 捕获
     * DuplicateKeyException 后回查已存在的行。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public CouponClaim markFailed(SeckillFailedClaim failedClaim) {
        CouponClaim existing = claimMapper.selectByClaimId(
                failedClaim.userId(), failedClaim.claimId());
        if (existing != null) {
            return existing;
        }
        CouponClaim claim = new CouponClaim();
        claim.setClaimId(failedClaim.claimId());
        claim.setAttemptId(failedClaim.attemptId());
        claim.setUserId(failedClaim.userId());
        claim.setTemplateId(failedClaim.templateId());
        claim.setStatus(CouponClaim.FAILED);
        claim.setFailReason(failedClaim.reason());
        claim.setClaimCount(failedClaim.claimCount() <= 0 ? 1 : failedClaim.claimCount());
        claimMapper.insert(claim);
        return claim;
    }

    public CouponClaim findByClaimId(Long userId, String claimId) {
        return claimMapper.selectByClaimId(userId, claimId);
    }

    /** 模板不满足秒杀发券条件时返回失败原因；返回 null 表示可以继续扣库存。 */
    private static String rejectReason(CouponTemplate tpl) {
        if (!isSeckillOnSale(tpl)) {
            return "INVALID";
        }
        LocalDateTime now = LocalDateTime.now();
        if (hasNotStarted(tpl, now)) {
            return "NOT_STARTED";
        }
        if (hasEnded(tpl, now)) {
            return "ENDED";
        }
        return null;
    }

    private CouponClaim issue(SeckillClaimMessage msg, CouponTemplate tpl, Long owned) {
        UserCoupon uc = buildUserCoupon(msg);
        userCouponMapper.insert(uc);
        // 券和 claim 在同一个事务：只有整笔提交成功，AFTER_COMMIT 监听器才会写「券到账」通知。
        // 撞 uk_claim_id 回滚时（别人已经先抢到终态）不会留下一条用户收不到的券的通知。
        events.publishEvent(new CouponIssuedEvent(msg.userId(), uc.getId(),
                tpl.getId(), tpl.getTitle()));

        CouponClaim claim = base(msg);
        claim.setStatus(CouponClaim.SUCCESS);
        claim.setUserCouponId(uc.getId());
        claim.setClaimCount((int) (owned == null ? 0 : owned) + 1);
        claimMapper.insert(claim);
        return claim;
    }

    private UserCoupon buildUserCoupon(SeckillClaimMessage msg) {
        UserCoupon uc = new UserCoupon();
        uc.setUserId(msg.userId());
        uc.setTemplateId(msg.templateId());
        uc.setMerchantId(msg.merchantId());
        uc.setThresholdAmount(msg.thresholdAmount() == null
                ? BigDecimal.ZERO : msg.thresholdAmount());
        uc.setDiscountAmount(msg.discountAmount() == null
                ? BigDecimal.ZERO : msg.discountAmount());
        uc.setStatus(UserCoupon.UNUSED);
        uc.setExpireAt(expireAt(msg));
        return uc;
    }

    private Long countOwned(SeckillClaimMessage msg) {
        return userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, msg.userId())
                .eq(UserCoupon::getTemplateId, msg.templateId()));
    }

    private CouponClaim insertFailed(SeckillClaimMessage msg, String reason) {
        CouponClaim claim = base(msg);
        claim.setStatus(CouponClaim.FAILED);
        claim.setFailReason(reason);
        claim.setClaimCount(msg.claimCount());
        claimMapper.insert(claim);
        return claim;
    }

    private CouponClaim base(SeckillClaimMessage msg) {
        CouponClaim claim = new CouponClaim();
        claim.setClaimId(msg.claimId());
        claim.setAttemptId(msg.attemptId());
        claim.setUserId(msg.userId());
        claim.setTemplateId(msg.templateId());
        return claim;
    }

    private LocalDateTime expireAt(SeckillClaimMessage msg) {
        long base = msg.expireAt() > 0
                ? msg.expireAt()
                : msg.claimAt() + TimeUnit.DAYS.toMillis(Math.max(1, msg.validDays()));
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(base), ZoneId.systemDefault());
    }

    private static int limitOf(CouponTemplate tpl) {
        return tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1
                ? 1 : tpl.getPerUserLimit();
    }

    private static boolean isSeckillOnSale(CouponTemplate tpl) {
        return tpl != null
                && Integer.valueOf(2).equals(tpl.getSaleMode())
                && tpl.getStatus() != null
                && tpl.getStatus() == 1;
    }

    private static boolean hasNotStarted(CouponTemplate tpl, LocalDateTime now) {
        return tpl.getStartAt() != null && tpl.getStartAt().isAfter(now);
    }

    private static boolean hasEnded(CouponTemplate tpl, LocalDateTime now) {
        return tpl.getEndAt() != null && !tpl.getEndAt().isAfter(now);
    }
}
