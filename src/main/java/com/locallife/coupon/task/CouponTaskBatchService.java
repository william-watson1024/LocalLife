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
        if (isAbandoned(current)) {
            return 0;
        }
        if (alreadyReserved(current)) {
            return current.getReservedCount();
        }
        int reserved = reserveStock(templateId, want);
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

    /** 批次已被中断结算：迟到消息不能再预扣，直接按 0 返回。 */
    private static boolean isAbandoned(CouponTaskBatch batch) {
        return batch != null && batch.getStatus() != null
                && batch.getStatus() == CouponTaskBatch.ABANDONED;
    }

    /** 已经预扣过：重投消息直接复用第一次的数量，不重复扣库存。 */
    private static boolean alreadyReserved(CouponTaskBatch batch) {
        return batch != null && batch.getReservedCount() != null && batch.getReservedCount() > 0;
    }

    /** 够就一次预扣 want，不够就退化成“能扣多少扣多少”。 */
    private int reserveStock(Long templateId, int want) {
        if (want <= 0) {
            return 0;
        }
        if (templateMapper.reserveIssuedCount(templateId, want) != 0) {
            return want;
        }
        Integer remaining = templateMapper.remainingCount(templateId);
        int partial = remaining == null ? 0 : Math.max(0, Math.min(remaining, want));
        return partial > 0 && templateMapper.reserveIssuedCount(templateId, partial) > 0 ? partial : 0;
    }
}
