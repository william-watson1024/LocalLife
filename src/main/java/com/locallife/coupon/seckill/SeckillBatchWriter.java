package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponClaimMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 批量 writer：批量查已有 claim、批量查限领、一次扣库存、批量插两张表。
 * 调用方保证同一批在同一模板、同一物理分片。
 */
@Component
@RequiredArgsConstructor
public class SeckillBatchWriter {

    private final SeckillBatchTemplateService templateService;
    private final UserCouponMapper userCouponMapper;
    private final CouponClaimMapper claimMapper;
    private final SeckillBatchEventPublisher eventPublisher;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<CouponClaim> persist(SeckillClaimBatch batch) {
        if (batch.messages().isEmpty()) {
            return List.of();
        }
        SeckillBatchTemplateService.TemplateSnapshot tpl =
                templateService.load(batch.templateId());
        Map<String, CouponClaim> resultByClaim = new LinkedHashMap<>();
        List<SeckillClaimMessage> candidates = new ArrayList<>();
        loadExisting(batch, resultByClaim, candidates);
        BatchResult batchResult = allocate(tpl, batch, candidates);
        save(batchResult);
        deductIssued(batch.templateId(), batch.bucketId(), batchResult.succeeded().size());
        for (CouponClaim claim : batchResult.failed()) {
            resultByClaim.put(claim.getClaimId(), claim);
        }
        for (CouponClaim claim : batchResult.succeeded()) {
            resultByClaim.put(claim.getClaimId(), claim);
        }
        List<CouponClaim> result = new ArrayList<>(batch.messages().size());
        for (SeckillClaimMessage msg : batch.messages()) {
            result.add(resultByClaim.get(msg.claimId()));
        }
        return result;
    }

    private void loadExisting(SeckillClaimBatch batch, Map<String, CouponClaim> resultByClaim,
                              List<SeckillClaimMessage> candidates) {
        Set<String> seen = new HashSet<>();
        List<SeckillClaimMessage> unique = new ArrayList<>();
        Set<Long> userIds = new HashSet<>();
        List<String> claimIds = new ArrayList<>();
        for (SeckillClaimMessage msg : batch.messages()) {
            if (seen.add(msg.claimId())) {
                unique.add(msg);
                userIds.add(msg.userId());
                claimIds.add(msg.claimId());
            }
        }
        Map<String, CouponClaim> existing = new HashMap<>();
        if (!claimIds.isEmpty()) {
            for (CouponClaim claim : claimMapper.selectByClaimIds(
                    new ArrayList<>(userIds), claimIds)) {
                existing.put(key(claim.getUserId(), claim.getClaimId()), claim);
            }
        }
        for (SeckillClaimMessage msg : unique) {
            CouponClaim claim = existing.get(key(msg.userId(), msg.claimId()));
            if (claim != null) {
                resultByClaim.put(msg.claimId(), claim);
            } else {
                candidates.add(msg);
            }
        }
    }

    /**
     * 扣发行量放在整批的最后一步：库存桶行锁只在这一句到 commit 之间被持有。
     * <p>
     * 曾经放在中间（先扣再插），行锁被持有整个事务，8 个并发批在这里排队，
     * 单批墙钟被推到 250~370ms。挪到最后后，扣减条件不成立会抛异常回滚整批，
     * 由消费端重投，语义与原来的「先扣再插」一致。
     */
    private void deductIssued(Long templateId, int bucketId, int issued) {
        if (issued <= 0) {
            return;
        }
        // 直到最后一次活动复核仍须有效。模板只读，不参与本地事务的写入。
        if (templateService.load(templateId) == null || !templateService.deduct(templateId, bucketId, issued)) {
            throw new IllegalStateException("发行量扣减失败，整批回滚 templateId=" + templateId);
        }
    }

    private BatchResult allocate(SeckillBatchTemplateService.TemplateSnapshot tpl,
                                 SeckillClaimBatch batch,
                                 List<SeckillClaimMessage> candidates) {
        List<CouponClaim> failed = new ArrayList<>();
        List<CouponClaim> succeeded = new ArrayList<>();
        List<UserCoupon> coupons = new ArrayList<>();
        if (tpl == null) {
            for (SeckillClaimMessage msg : candidates) {
                failed.add(SeckillBatchCouponFactory.claim(
                        msg, CouponClaim.FAILED, "INVALID", null, msg.claimCount()));
            }
            return new BatchResult(failed, succeeded, coupons);
        }
        Map<Long, Integer> owned = ownedCounts(batch.templateId(), candidates);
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
        return new BatchResult(failed, succeeded, coupons);
    }

    private Map<Long, Integer> ownedCounts(Long templateId, List<SeckillClaimMessage> messages) {
        List<Long> userIds = messages.stream().map(SeckillClaimMessage::userId).distinct().toList();
        Map<Long, Integer> owned = new HashMap<>();
        if (userIds.isEmpty()) {
            return owned;
        }
        for (Map<String, Object> row : userCouponMapper.selectTemplateCounts(templateId, userIds)) {
            Long userId = asLong(row.get("userId"));
            Integer count = asInt(row.get("cnt"));
            if (userId != null && count != null) {
                owned.put(userId, count);
            }
        }
        return owned;
    }

    private void save(BatchResult batchResult) {
        if (!batchResult.coupons().isEmpty()) {
            userCouponMapper.insertBatch(batchResult.coupons());
        }
        List<CouponClaim> toInsert = new ArrayList<>(
                batchResult.failed().size() + batchResult.succeeded().size());
        toInsert.addAll(batchResult.failed());
        toInsert.addAll(batchResult.succeeded());
        if (!toInsert.isEmpty()) {
            claimMapper.insertBatch(toInsert);
        }
    }

    private static String key(Long userId, String claimId) {
        return userId + "\u0000" + claimId;
    }

    private static Long asLong(Object value) {
        return value instanceof Number number ? number.longValue()
                : value == null ? null : Long.valueOf(String.valueOf(value));
    }

    private static Integer asInt(Object value) {
        return value instanceof Number number ? number.intValue()
                : value == null ? null : Integer.valueOf(String.valueOf(value));
    }

    private record BatchResult(List<CouponClaim> failed, List<CouponClaim> succeeded,
                               List<UserCoupon> coupons) {
    }
}
