package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 批次库存预扣/回补与台账更新在同一个默认库事务里，崩溃后不会只落一半。 */
@Service
@RequiredArgsConstructor
public class CouponTaskBatchService {

    private final CouponTemplateMapper templateMapper;
    private final CouponTaskBatchMapper batchMapper;

    /** @return 实际预扣数量 */
    @Transactional
    public int reserve(CouponTaskBatch batch, Long templateId, int want) {
        CouponTaskBatch current = batchMapper.selectById(batch.getId());
        if (current != null && current.getStatus() != null
                && current.getStatus() == CouponTaskBatch.ABANDONED) {
            return 0;
        }
        if (current != null && current.getReservedCount() != null && current.getReservedCount() > 0) {
            return current.getReservedCount();
        }
        int reserved = 0;
        if (want > 0) {
            if (templateMapper.reserveIssuedCount(templateId, want) == 0) {
                Integer remaining = templateMapper.remainingCount(templateId);
                int partial = remaining == null ? 0 : Math.max(0, Math.min(remaining, want));
                if (partial > 0 && templateMapper.reserveIssuedCount(templateId, partial) > 0) {
                    reserved = partial;
                }
            } else {
                reserved = want;
            }
        }
        batch.setReservedCount(reserved);
        batch.setStatus(CouponTaskBatch.PROCESSING);
        batchMapper.updateById(batch);
        return reserved;
    }

    /** @return true 本次真正置 DONE；false 批次已被中断结算为 ABANDONED */
    @Transactional
    public boolean done(CouponTaskBatch batch, Long templateId, int success, int released) {
        int updated = batchMapper.update(null, new LambdaUpdateWrapper<CouponTaskBatch>()
                .eq(CouponTaskBatch::getId, batch.getId())
                .in(CouponTaskBatch::getStatus, CouponTaskBatch.PENDING, CouponTaskBatch.PROCESSING)
                .set(CouponTaskBatch::getStatus, CouponTaskBatch.DONE)
                .set(CouponTaskBatch::getSuccessCount, success)
                .set(CouponTaskBatch::getReleasedCount, released));
        if (updated == 0) {
            return false;
        }
        if (released > 0) {
            // 预扣多少就退多少；模板侧有 issued_count >= count 的保护
            templateMapper.releaseIssuedCount(templateId, released);
        }
        batch.setSuccessCount(success);
        batch.setReleasedCount(released);
        batch.setStatus(CouponTaskBatch.DONE);
        return true;
    }
}
