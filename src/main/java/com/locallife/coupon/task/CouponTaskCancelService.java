package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 取消/中断时把未完成批次的预扣释放掉，避免库存挂在账上。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskCancelService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskBatchService batchService;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;

    public void releaseOpenBatches(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null) return;
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        for (CouponTaskBatch batch : batchMapper.selectPendingList(taskId)) {
            int reserved = batch.getReservedCount() == null ? 0 : batch.getReservedCount();
            if (tpl != null) {
                batchService.done(batch, tpl.getId(), 0, reserved);
            } else {
                batch.setStatus(CouponTaskBatch.DONE);
                batchMapper.updateById(batch);
            }
            progress.deleteBatch(taskId, batch.getBatchNo());
        }
        if (tpl != null) stockService.clear(tpl.getId());
        log.info("[定向发券] 释放未完成批次 taskId={}", taskId);
    }
}
