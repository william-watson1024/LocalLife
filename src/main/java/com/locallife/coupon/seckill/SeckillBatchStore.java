package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.mapper.CouponClaimMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 批量发券的持久化：查已有 claim、查用户已领次数、写用户券和领取记录。 */
@Component
@RequiredArgsConstructor
class SeckillBatchStore {

    private final UserCouponMapper userCouponMapper;
    private final CouponClaimMapper claimMapper;

    /** 同一批内先按 claimId 去重，再找出已落终态的 claim；其余进入候选。 */
    ExistingClaims loadExisting(SeckillClaimBatch batch) {
        Map<String, SeckillClaimMessage> unique = new LinkedHashMap<>();
        for (SeckillClaimMessage msg : batch.messages()) {
            unique.putIfAbsent(msg.claimId(), msg);
        }
        Map<String, CouponClaim> resultByClaim = new LinkedHashMap<>();
        List<SeckillClaimMessage> candidates = new ArrayList<>();
        Map<String, CouponClaim> existing = new LinkedHashMap<>();
        if (!unique.isEmpty()) {
            List<Long> userIds = unique.values().stream()
                    .map(SeckillClaimMessage::userId).distinct().toList();
            List<String> claimIds = unique.values().stream()
                    .map(SeckillClaimMessage::claimId).toList();
            for (CouponClaim claim : claimMapper.selectByClaimIds(userIds, claimIds)) {
                existing.put(key(claim.getUserId(), claim.getClaimId()), claim);
            }
        }
        for (SeckillClaimMessage msg : unique.values()) {
            CouponClaim claim = existing.get(key(msg.userId(), msg.claimId()));
            if (claim != null) {
                resultByClaim.put(msg.claimId(), claim);
            } else {
                candidates.add(msg);
            }
        }
        return new ExistingClaims(resultByClaim, candidates);
    }

    Map<Long, Integer> ownedCounts(Long templateId, List<SeckillClaimMessage> messages) {
        List<Long> userIds = messages.stream().map(SeckillClaimMessage::userId).distinct().toList();
        Map<Long, Integer> owned = new LinkedHashMap<>();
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

    void save(SeckillBatchAllocation allocation) {
        if (!allocation.coupons().isEmpty()) {
            userCouponMapper.insertBatch(allocation.coupons());
        }
        List<CouponClaim> toInsert = new ArrayList<>(
                allocation.failed().size() + allocation.succeeded().size());
        toInsert.addAll(allocation.failed());
        toInsert.addAll(allocation.succeeded());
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

    record ExistingClaims(Map<String, CouponClaim> resultByClaim,
                          List<SeckillClaimMessage> candidates) {
    }
}
