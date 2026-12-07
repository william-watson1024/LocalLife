package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * V2 读取阶段的崩溃恢复：处理“批次已暂存/消息未确认”窗口留下的未完成批次。
 * <p>
 * - 暂存完整：补发消息，断点推进到该批 to_row；
 * - 暂存丢失/不完整：不能重发空批次，结算库存后把断点回退到该批 from_row 前，重读。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class CouponTaskV2PendingRecovery {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskProgressService progress;
    private final CouponTaskPublisher publisher;
    private final CouponTaskBatchSettlementService settlementService;
    private final CouponTaskStockService stockService;

    void recover(CouponTask task, CouponTemplate tpl) {
        Recovery recovery = new Recovery(task.getReadRow() == null ? 0 : task.getReadRow());
        for (CouponTaskBatch pending : batchMapper.selectPendingList(task.getId())) {
            recoverBatch(task, pending, tpl, recovery);
        }
        if (recovery.rewindRow > 0) {
            int target = Math.max((task.getStartRow() == null ? 1 : task.getStartRow()) - 1,
                    recovery.rewindRow - 1);
            taskMapper.setReadRow(task.getId(), target);
            progress.markReadRow(task.getId(), target);
        } else if (recovery.maxRow > 0) {
            taskMapper.updateReadRow(task.getId(), recovery.maxRow);
            progress.markReadRow(task.getId(), recovery.maxRow);
        }
        if (recovery.abandoned) {
            rebuildStock(tpl);
        }
    }

    private void recoverBatch(CouponTask task, CouponTaskBatch pending, CouponTemplate tpl,
                              Recovery recovery) {
        int expected = pending.getUserCount() == null ? 0 : pending.getUserCount();
        int actual = progress.batchMembers(task.getId(), pending.getBatchNo()).size();
        if (actual < expected) {
            abandonMissingBatch(task, pending, tpl, actual, recovery);
            return;
        }
        if (expected > 0) {
            publisher.publishBatch(task, pending.getBatchNo(), expected,
                    pending.getFromRow(), pending.getToRow());
        }
        recovery.maxRow = Math.max(recovery.maxRow, pending.getToRow() == null ? 0 : pending.getToRow());
        log.info("[定向发券V2] 补发未完成批次 taskId={} batch={}",
                task.getId(), pending.getBatchNo());
    }

    private void abandonMissingBatch(CouponTask task, CouponTaskBatch pending, CouponTemplate tpl,
                                     int actual, Recovery recovery) {
        int expected = pending.getUserCount() == null ? 0 : pending.getUserCount();
        if (settlementService.abandon(task, pending, tpl.getId())) {
            recovery.abandoned = true;
            recovery.rewindRow = recovery.rewindRow == 0
                    ? pending.getFromRow()
                    : Math.min(recovery.rewindRow, pending.getFromRow());
        }
        progress.deleteBatch(task.getId(), pending.getBatchNo());
        log.warn("[定向发券V2] 批次暂存缺失，回退重读 taskId={} batch={} expected={} actual={}",
                task.getId(), pending.getBatchNo(), expected, actual);
    }

    /** 已放弃批次的预扣已经结算，按最新的 DB 余量重建缓存。 */
    private void rebuildStock(CouponTemplate tpl) {
        CouponTemplate latest = templateMapper.selectById(tpl.getId());
        if (latest == null) {
            stockService.clear(tpl.getId());
            return;
        }
        stockService.reset(latest.getId(),
                Math.max(0, nvl(latest.getTotalCount()) - nvl(latest.getIssuedCount())));
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    /** 未完成批次恢复的累计结果：要回退到哪一行、断点最大推进到哪、是否有批次被放弃。 */
    private static final class Recovery {

        private int maxRow;
        private int rewindRow;
        private boolean abandoned;

        private Recovery(int maxRow) {
            this.maxRow = maxRow;
        }
    }
}
