package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * V2 分发前的批次准备：任务、批次台账、模板、任务状态与暂存成员校验。
 * <p>
 * 任何一项不满足都先按“这批不再发”结算，再交给收尾屏障；返回 null 表示本消息处理完。
 * 准备阶段只读台账与暂存，不写 user_coupon。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class CouponTaskV2BatchPreparer {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskProgressService progress;
    private final CouponTaskV2BatchSettler settler;
    private final CouponTaskV2TaskLifecycle lifecycle;

    CouponTaskV2BatchRun prepare(CouponTaskDispatchMessage message) {
        long t0 = System.nanoTime();
        CouponTask task = taskMapper.selectById(message.taskId());
        if (task == null) return null;
        CouponTaskBatch batch = batchMapper.selectByTaskBatch(task.getId(), message.batchNo());
        if (batch == null) {
            log.warn("[定向发券V2] 批次台账不存在 taskId={} batch={}", task.getId(), message.batchNo());
            return null;
        }
        if (isSettled(batch)) {
            return null;
        }
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (tpl == null || !isRunning(task)) {
            abandon(task, batch, tpl);
            return null;
        }
        long tSetup = System.nanoTime();

        List<CouponTaskStageUser> staged =
                CouponTaskStageUser.parseAll(progress.batchMembers(task.getId(), batch.getBatchNo()));
        if (staged.isEmpty()) {
            // 暂存丢失：不能按“空批次成功”处理，否则这批用户会被跳过。
            abandon(task, batch, tpl);
            return null;
        }
        long tMembers = System.nanoTime();

        CouponTaskV2BatchRun run = new CouponTaskV2BatchRun(task, batch, tpl, staged);
        run.t0 = t0;
        run.tSetup = tSetup;
        run.tMembers = tMembers;
        return run;
    }

    /** 结算被放弃的批次并触发收尾屏障；两处失败分支共用。 */
    private void abandon(CouponTask task, CouponTaskBatch batch, CouponTemplate tpl) {
        settler.abandon(task, batch, tpl);
        lifecycle.finalizeTask(task.getId());
    }

    private static boolean isRunning(CouponTask task) {
        return task != null && task.getStatus() != null && task.getStatus() == CouponTask.RUNNING;
    }

    private static boolean isSettled(CouponTaskBatch batch) {
        return batch.getStatus() != null
                && (batch.getStatus() == CouponTaskBatch.DONE
                || batch.getStatus() == CouponTaskBatch.ABANDONED);
    }
}
