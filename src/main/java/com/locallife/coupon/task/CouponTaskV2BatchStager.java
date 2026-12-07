package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * V2 读取阶段的批次暂存与投递：攒批、扣缓存库存、写失败明细、写台账、发批次消息。
 * <p>
 * 取消检查收敛到批次边界（默认 5,000 行一次）：读到一半被取消时，这个 buffer 不会暂存/发消息。
 * 暂存、台账、投递三步的失败清理都在这里，避免读取主流程被库存/消息回滚细节淹没。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class CouponTaskV2BatchStager {

    private static final long MS_PER_NANO = 1_000_000L;

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;
    private final CouponTaskPublisher publisher;
    private final CouponTaskV2StockClaim stockClaim;

    /** 断点之前的行只补进去重集合；同一用户只进一次 buffer，攒够一批就写。 */
    void collect(CouponTask task, CouponTemplate tpl, CouponTaskV2ReadState state,
                 CouponTaskExcelService.Row row) {
        if (row.rowNo() < state.startRow || row.rowNo() <= state.checkpoint) {
            state.seen.add(row.userId());
            return;
        }
        if (!state.seen.add(row.userId())) return;

        state.buffer.add(row);
        state.lastRow = row.rowNo();
        if (state.buffer.size() >= state.batchSize) {
            flush(task, tpl, new ArrayList<>(state.buffer), state.lastRow);
            state.buffer.clear();
        }
    }

    /** 读完最后不足一批的缓冲。 */
    void finish(CouponTask task, CouponTemplate tpl, CouponTaskV2ReadState state) {
        if (!state.buffer.isEmpty()) {
            flush(task, tpl, state.buffer, state.lastRow);
        }
    }

    private void flush(CouponTask task, CouponTemplate tpl,
                       List<CouponTaskExcelService.Row> rows, int lastRow) {
        if (rows.isEmpty()) return;
        long t0 = System.nanoTime();
        checkReaderActive(task);
        long tCheck = System.nanoTime();
        int batchNo = batchMapper.maxBatchNo(task.getId()) + 1;
        CouponTaskV2StockClaim.Split split = stockClaim.claim(tpl, rows);
        if (!split.soldOut().isEmpty()) {
            failMapper.insertBatch(split.soldOut().stream()
                    .map(row -> CouponTaskFails.open(task, batchNo, row.userId(), row.rowNo(),
                            CouponTaskFailReason.SOLD_OUT))
                    .toList());
        }
        if (split.staged().isEmpty()) {
            taskMapper.updateReadRow(task.getId(), lastRow);
            progress.markReadRow(task.getId(), lastRow);
            return;
        }
        long tStock = System.nanoTime();

        // 先 stage 再写台账：避免“台账已写、暂存没写”时重启重发空批次。
        CouponTaskBatch batch = newBatch(task, batchNo, rows, split.staged().size());
        stageRows(task, tpl, batch, split.staged());
        long tStage = System.nanoTime();
        insertLedger(task, tpl, batch, split.staged());
        long tLedger = System.nanoTime();
        publishBatch(task, tpl, batch, split.staged());
        long tPublish = System.nanoTime();

        taskMapper.updateReadRow(task.getId(), lastRow);
        progress.markReadRow(task.getId(), lastRow);
        progress.refreshReaderLock(task.getId());
        long tRow = System.nanoTime();
        log.info("[定向发券V2][profile] reader batch={} users={} check={}ms stock={}ms stage={}ms ledger={}ms publish={}ms row={}ms total={}ms",
                batchNo, split.staged().size(), ms(t0, tCheck), ms(tCheck, tStock), ms(tStock, tStage),
                ms(tStage, tLedger), ms(tLedger, tPublish), ms(tPublish, tRow), ms(t0, tRow));
    }

    /** 任务已停止（被中断/取消）时抛 ReaderStopped，取消标记则抛 ReaderCancelled。 */
    private void checkReaderActive(CouponTask task) {
        CouponTask latest = taskMapper.selectById(task.getId());
        if (latest == null || latest.getStatus() == null
                || latest.getStatus() != CouponTask.RUNNING) {
            throw new CouponTaskV2ReaderStopped();
        }
        if (progress.cancelled(task.getId())) throw new CouponTaskV2ReaderCancelled();
    }

    private CouponTaskBatch newBatch(CouponTask task, int batchNo,
                                     List<CouponTaskExcelService.Row> rows, int userCount) {
        CouponTaskBatch batch = new CouponTaskBatch();
        batch.setId(IdWorker.getId());
        batch.setTaskId(task.getId());
        batch.setBatchNo(batchNo);
        // 台账范围覆盖整批候选行（含库存不足的尾部），与读取断点/重读范围一致
        batch.setFromRow(rows.getFirst().rowNo());
        batch.setToRow(rows.getLast().rowNo());
        batch.setUserCount(userCount);
        batch.setReservedCount(0);
        batch.setSuccessCount(0);
        batch.setReleasedCount(0);
        batch.setStatus(CouponTaskBatch.PENDING);
        return batch;
    }

    /** 暂存失败：删缓存并把刚扣的库存退回去，让消息重投时重读这一批。 */
    private void stageRows(CouponTask task, CouponTemplate tpl, CouponTaskBatch batch,
                           List<CouponTaskExcelService.Row> staged) {
        try {
            progress.stage(task.getId(), batch.getBatchNo(), staged);
        } catch (RuntimeException e) {
            progress.deleteBatch(task.getId(), batch.getBatchNo());
            stockService.restore(tpl.getId(), staged.size());
            throw e;
        }
    }

    /** 台账写失败：stage 已成功，这里要同时清理暂存和库存，避免留下没有台账的批次。 */
    private void insertLedger(CouponTask task, CouponTemplate tpl, CouponTaskBatch batch,
                              List<CouponTaskExcelService.Row> staged) {
        try {
            batchMapper.insert(batch);
        } catch (RuntimeException e) {
            progress.deleteBatch(task.getId(), batch.getBatchNo());
            stockService.restore(tpl.getId(), staged.size());
            throw e;
        }
    }

    /** 投递失败：批次置 FAILED 并回滚暂存/库存，让重投时重新读这一批。 */
    private void publishBatch(CouponTask task, CouponTemplate tpl, CouponTaskBatch batch,
                              List<CouponTaskExcelService.Row> staged) {
        try {
            publisher.publishBatch(task, batch.getBatchNo(), staged.size(),
                    batch.getFromRow(), batch.getToRow());
        } catch (RuntimeException e) {
            batch.setStatus(CouponTaskBatch.FAILED);
            batchMapper.updateById(batch);
            progress.deleteBatch(task.getId(), batch.getBatchNo());
            stockService.restore(tpl.getId(), staged.size());
            throw e;
        }
    }

    private static long ms(long from, long to) {
        return (to - from) / MS_PER_NANO;
    }
}
