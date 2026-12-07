package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * V2 批次结算：失败明细落库、父失败核销、成功/回补数量、进度清理与两行运维日志。
 * <p>
 * 被放弃批次（暂存丢失/任务已中断）也在这里结算：保留已插入的券，只释放确实没用到的预扣。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class CouponTaskV2BatchSettler {

    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTaskBatchService batchService;
    private final CouponTaskBatchSettlementService settlementService;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;

    /** 结算这批：成功数、回补数、失败明细与进度/库存缓存收尾。 */
    void settle(CouponTaskV2BatchRun run) {
        run.fails.addAll(run.inserted.fails());
        if (run.task.getParentTaskId() != null && (!run.existing.isEmpty() || !run.toIssue.isEmpty())) {
            List<Long> resolved = new ArrayList<>(run.existing);
            run.toIssue.forEach(u -> resolved.add(u.userId()));
            failMapper.resolveBatch(run.task.getParentTaskId(), resolved, run.task.getId());
        }
        int success = run.existing.size() + run.inserted.issued();
        int newTotal = Math.max(0, success - run.initialExisting);
        int released = Math.max(0, run.reserved - newTotal);

        if (!run.fails.isEmpty()) failMapper.insertBatch(run.fails);
        batchService.done(run.batch, run.tpl.getId(), success, released);
        progress.deleteBatch(run.task.getId(), run.batch.getBatchNo());
        long tDone = System.nanoTime();

        int restoreRedis = Math.max(0, run.staged.size() - newTotal);
        stockService.restore(run.tpl.getId(), restoreRedis);
        log.info("[定向发券V2] 批次完成 taskId={} batch={} staged={} success={} failed={} reserved={} released={}",
                run.task.getId(), run.batch.getBatchNo(), run.staged.size(), success, run.fails.size(),
                run.reserved, released);
        log.info("[定向发券V2][profile] dispatch batch={} users={} setup={}ms members={}ms existing={}ms users={}ms counts={}ms reserve={}ms insert={}ms done={}ms total={}ms",
                run.batch.getBatchNo(), run.staged.size(), ms(run.t0, run.tSetup), ms(run.tSetup, run.tMembers),
                ms(run.tMembers, run.tExisting), ms(run.tExisting, run.tUsers), ms(run.tUsers, run.tCounts),
                ms(run.tCounts, run.tReserve), ms(run.tReserve, run.tInsert), ms(run.tInsert, tDone),
                ms(run.t0, tDone));
    }

    /** 任务已中断/取消时，把未完成批次按“实际已发数”结算，而不是无脑退全部预扣。 */
    void abandon(CouponTask task, CouponTaskBatch batch, CouponTemplate tpl) {
        if (tpl == null) {
            batch.setStatus(CouponTaskBatch.ABANDONED);
            batchMapper.updateById(batch);
        } else {
            settlementService.abandon(task, batch, tpl.getId());
        }
        progress.deleteBatch(task.getId(), batch.getBatchNo());
    }

    private static long ms(long from, long to) {
        return (to - from) / 1_000_000;
    }
}
