package com.locallife.coupon.task;

import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * V2 批次库存预扣：扣多少发多少，剩下的记“已发完”；台账已被看门狗结算时不能再插券。
 * <p>
 * 预扣只写 coupon_task_batch / coupon_template，不碰 Redis 库存（读取阶段已扣）。
 */
@Component
@RequiredArgsConstructor
class CouponTaskV2QuotaReserver {

    private final CouponTaskBatchService batchService;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskProgressService progress;

    void reserve(CouponTaskV2BatchRun run) {
        run.reserved = batchService.reserve(run.batch, run.tpl.getId(), run.eligible.size());
        run.tReserve = System.nanoTime();
        CouponTaskBatch latest = batchMapper.selectById(run.batch.getId());
        if (latest != null && latest.getStatus() != null
                && latest.getStatus() == CouponTaskBatch.ABANDONED) {
            // 看门狗已经把这批结算掉了，迟到消息不能再插券
            progress.deleteBatch(run.task.getId(), run.batch.getBatchNo());
            run.abandoned = true;
            return;
        }
        run.toIssue = new ArrayList<>(run.eligible.subList(0, Math.min(run.reserved, run.eligible.size())));
        for (int i = run.reserved; i < run.eligible.size(); i++) {
            run.fails.add(CouponTaskFails.open(run.task, run.batch.getBatchNo(),
                    run.eligible.get(i).userId(), run.eligible.get(i).rowNo(),
                    CouponTaskFailReason.SOLD_OUT));
        }
    }
}
