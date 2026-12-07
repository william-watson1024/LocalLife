package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 任务取消与中断的收尾：状态 CAS 与未完成批次的预扣释放。
 * <p>
 * 取消只允许 PENDING/RUNNING/PARSING；状态被并发改掉时按冲突返回，
 * 释放动作由 {@link #releaseOpenBatches} 负责，避免库存挂在账上。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskCancelService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskService taskService;
    private final CouponTaskBatchSettlementService settlementService;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;

    /** 商家取消任务：先 CAS 改状态，再释放未完成批次；重复取消直接返回当前行。 */
    public CouponTask cancel(Long merchantId, Long taskId) {
        CouponTask task = taskService.detail(merchantId, taskId);
        if (task.getStatus() != null && task.getStatus() == CouponTask.CANCELLED) return task;
        if (!task.canCancel()) {
            throw new BizException(ResultCode.BIZ_ERROR, "当前状态不能取消");
        }
        int affected = taskMapper.update(null, new LambdaUpdateWrapper<CouponTask>()
                .eq(CouponTask::getId, taskId)
                .eq(CouponTask::getMerchantId, merchantId)
                .in(CouponTask::getStatus, CouponTask.PENDING, CouponTask.RUNNING, CouponTask.PARSING)
                .set(CouponTask::getStatus, CouponTask.CANCELLED)
                .set(CouponTask::getFinishedAt, LocalDateTime.now()));
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "任务状态已变化，请刷新");
        }
        progress.markCancelled(taskId);
        releaseOpenBatches(taskId);
        return taskMapper.selectById(taskId);
    }

    public void releaseOpenBatches(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null) return;
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        for (CouponTaskBatch batch : batchMapper.selectPendingList(taskId)) {
            if (tpl != null) {
                settlementService.abandon(task, batch, tpl.getId());
            } else {
                batch.setStatus(CouponTaskBatch.ABANDONED);
                batchMapper.updateById(batch);
            }
            progress.deleteBatch(taskId, batch.getBatchNo());
        }
        if (tpl != null) stockService.clear(tpl.getId());
        log.info("[定向发券] 释放未完成批次 taskId={}", taskId);
    }
}
