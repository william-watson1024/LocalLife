package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 批量 writer：在一个本地事务里完成已有 claim 幂等、批量分配、写两张表和扣本库库存桶。
 * 调用方保证同一批在同一模板、同一物理分片。
 */
@Component
@RequiredArgsConstructor
public class SeckillBatchWriter {

    private final SeckillBatchStore store;
    private final SeckillBatchAllocator allocator;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<CouponClaim> persist(SeckillClaimBatch batch) {
        if (batch.messages().isEmpty()) {
            return List.of();
        }
        SeckillBatchStore.ExistingClaims existing = store.loadExisting(batch);
        SeckillBatchAllocation allocation = allocator.allocate(batch, existing.candidates());
        store.save(allocation);
        allocator.deductIssued(batch, allocation.succeeded().size());
        LinkedHashMap<String, CouponClaim> resultByClaim = new LinkedHashMap<>(existing.resultByClaim());
        for (CouponClaim claim : allocation.failed()) {
            resultByClaim.put(claim.getClaimId(), claim);
        }
        for (CouponClaim claim : allocation.succeeded()) {
            resultByClaim.put(claim.getClaimId(), claim);
        }
        List<CouponClaim> result = new ArrayList<>(batch.messages().size());
        for (SeckillClaimMessage msg : batch.messages()) {
            result.add(resultByClaim.get(msg.claimId()));
        }
        return result;
    }
}
