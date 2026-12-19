package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.UserCoupon;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 批量发券的分配：限领判断、按本桶剩余量切分成功/售罄，并登记券到账事件。 */
@Component
@RequiredArgsConstructor
class SeckillBatchAllocator {

    private final SeckillBatchTemplateService templateService;
    private final SeckillBatchStore store;
    private final SeckillBatchEventPublisher eventPublisher;

    SeckillBatchAllocation allocate(SeckillClaimBatch batch, List<SeckillClaimMessage> candidates) {
        var tpl = templateService.load(batch.templateId());
        List<CouponClaim> failed = new ArrayList<>();
        List<CouponClaim> succeeded = new ArrayList<>();
        List<UserCoupon> coupons = new ArrayList<>();
        if (tpl == null) {
            for (SeckillClaimMessage msg : candidates) {
                failed.add(SeckillBatchCouponFactory.claim(
                        msg, CouponClaim.FAILED, "INVALID", null, msg.claimCount()));
            }
            return new SeckillBatchAllocation(failed, succeeded, coupons);
        }
        Map<Long, Integer> owned = store.ownedCounts(batch.templateId(), candidates);
        Map<String, Integer> claimCounts = new HashMap<>();
        List<SeckillClaimMessage> eligible = new ArrayList<>();
        for (SeckillClaimMessage msg : candidates) {
            int count = owned.getOrDefault(msg.userId(), 0);
            if (count >= tpl.perUserLimit()) {
                failed.add(SeckillBatchCouponFactory.claim(
                        msg, CouponClaim.FAILED, "LIMIT_REACHED", null, msg.claimCount()));
            } else {
                owned.put(msg.userId(), count + 1);
                claimCounts.put(msg.claimId(), count + 1);
                eligible.add(msg);
            }
        }
        int issueCount = eligible.isEmpty()
                ? 0
                : Math.min(eligible.size(), templateService.remaining(batch.templateId(), batch.bucketId()));
        for (int i = 0; i < eligible.size(); i++) {
            SeckillClaimMessage msg = eligible.get(i);
            if (i < issueCount) {
                UserCoupon coupon = SeckillBatchCouponFactory.coupon(msg);
                coupons.add(coupon);
                succeeded.add(SeckillBatchCouponFactory.claim(msg, CouponClaim.SUCCESS, null,
                        coupon.getId(), claimCounts.getOrDefault(msg.claimId(), 1)));
                eventPublisher.couponIssued(msg.userId(), coupon.getId(),
                        tpl.id(), tpl.title());
            } else {
                failed.add(SeckillBatchCouponFactory.claim(
                        msg, CouponClaim.FAILED, "SOLD_OUT", null, msg.claimCount()));
            }
        }
        return new SeckillBatchAllocation(failed, succeeded, coupons);
    }

    /**
     * 扣发行量放在整批的最后一步：库存桶行锁只在这一句到 commit 之间被持有。
     * <p>
     * 曾经放在中间（先扣再插），行锁被持有整个事务，8 个并发批在这里排队，
     * 单批墙钟被推到 250~370ms。挪到最后后，扣减条件不成立会抛异常回滚整批，
     * 由消费端重投，语义与原来的「先扣再插」一致。
     */
    void deductIssued(SeckillClaimBatch batch, int issued) {
        if (issued <= 0) {
            return;
        }
        // 直到最后一次活动复核仍须有效。模板只读，不参与本地事务的写入。
        if (templateService.load(batch.templateId()) == null
                || !templateService.deduct(batch.templateId(), batch.bucketId(), issued)) {
            throw new IllegalStateException("发行量扣减失败，整批回滚 templateId=" + batch.templateId());
        }
    }
}
