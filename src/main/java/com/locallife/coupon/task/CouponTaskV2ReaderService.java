package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * V2 读取阶段：只解析 Excel、扣 Redis 库存、把用户按批放进 Redis，然后发批次消息。
 * 真正写 DB 在 {@link CouponTaskV2DispatchService}，读取阶段不碰 user_coupon。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskV2ReaderService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskExcelService excelService;
    private final CouponTaskStockService stockService;
    private final CouponTaskProgressService progress;
    private final CouponTaskPublisher publisher;
    private final CouponTaskBatchSettlementService settlementService;
    private final CouponTaskService taskService;
    private final CouponTaskProperties properties;

    public void execute(Long taskId) {
        CouponTask task = startReading(taskId);
        if (task == null) {
            return;
        }
        try {
            CouponTemplate tpl = requireUsableTemplate(task);
            if (tpl == null) {
                return;
            }
            prepareStock(task, tpl);
            recoverPending(task, tpl);
            readRows(taskId, tpl);
        } catch (ReaderCancelled e) {
            CouponTask latest = taskMapper.selectById(taskId);
            if (latest != null && latest.getStatus() == CouponTask.RUNNING) {
                taskMapper.fail(taskId, CouponTask.CANCELLED, "已取消");
            }
            log.info("[定向发券V2] 读取阶段取消 taskId={}", taskId);
        } catch (ReaderStopped e) {
            log.info("[定向发券V2] 任务已停止，读取退出 taskId={}", taskId);
        } catch (RuntimeException e) {
            // 不吞异常：让 RocketMQ 重投，从 task.read_row 继续
            log.error("[定向发券V2] 读取异常 taskId={}", taskId, e);
            throw e;
        } finally {
            progress.unlockReader(taskId);
        }
    }

    /** 抢占读取权：终态/取消直接退出；PENDING 先 CAS 成 RUNNING；同一任务只允许一个读取者。 */
    private CouponTask startReading(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || task.terminal()) return null;
        if (task.getStatus() == CouponTask.PENDING) {
            if (taskMapper.markRunning(taskId) == 0) return null;
            task = taskMapper.selectById(taskId);
        }
        if (task.getStatus() == null || task.getStatus() == CouponTask.CANCELLED) return null;
        if (!progress.tryReaderLock(taskId)) {
            log.info("[定向发券V2] 已有读取者 taskId={}", taskId);
            return null;
        }
        return task;
    }

    /** 券模板不可用（下架/非定向券）时任务直接失败，不再进入读取。 */
    private CouponTemplate requireUsableTemplate(CouponTask task) {
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1
                || !Integer.valueOf(3).equals(tpl.getSaleMode())) {
            taskMapper.fail(task.getId(), CouponTask.FAILED, "券模板不可用");
            return null;
        }
        return tpl;
    }

    /** 有在途批次时保留缓存里的预扣；没有在途批次时按 DB 余量重建，修正崩溃窗口的重复扣减。 */
    private void prepareStock(CouponTask task, CouponTemplate tpl) {
        int remaining = Math.max(0, nvl(tpl.getTotalCount()) - nvl(tpl.getIssuedCount()));
        if (batchMapper.selectPendingList(task.getId()).isEmpty()) {
            stockService.reset(tpl.getId(), remaining);
        } else {
            stockService.ensure(tpl.getId(), remaining);
        }
    }

    /** 从断点开始流式读 Excel，按 batchSize 切批：读满就 flush，最后剩下的补一次。 */
    private void readRows(Long taskId, CouponTemplate tpl) {
        CouponTask task = taskMapper.selectById(taskId);
        ReadState state = new ReadState(task, properties.getBatchSize());
        long tRead = System.nanoTime();
        log.info("[定向发券V2][profile] reader start taskId={} checkpoint={} startRow={}",
                taskId, state.checkpoint, state.startRow);

        excelService.read(taskService.pathOf(task), row -> collectRow(task, tpl, state, row));

        if (!state.buffer.isEmpty()) {
            flush(task, tpl, state.buffer, state.lastRow);
        }
        log.info("[定向发券V2][profile] reader read-done taskId={} lastRow={} read={}ms",
                taskId, state.lastRow, ms(tRead, System.nanoTime()));
        progress.markReaderDone(taskId);
        taskMapper.updateReadRow(taskId, state.lastRow);
        publisher.publishEnd(task);
        log.info("[定向发券V2] 读取完成 taskId={} readRow={}", taskId, state.lastRow);
    }

    /** 断点之前的行只补进去重集合；同一用户只进一次 buffer，攒够一批就写。 */
    private void collectRow(CouponTask task, CouponTemplate tpl, ReadState state,
                            CouponTaskExcelService.Row row) {
        if (row.rowNo() < state.startRow || row.rowNo() <= state.checkpoint) {
            state.seen.add(row.userId());
            return;
        }
        if (!state.seen.add(row.userId())) return;

        state.buffer.add(row);
        state.lastRow = row.rowNo();
        if (state.buffer.size() >= properties.getBatchSize()) {
            flush(task, tpl, new ArrayList<>(state.buffer), state.lastRow);
            state.buffer.clear();
        }
    }

    private void flush(CouponTask task, CouponTemplate tpl,
                       List<CouponTaskExcelService.Row> rows, int lastRow) {
        if (rows.isEmpty()) return;
        long t0 = System.nanoTime();
        // 取消检查收敛到批次边界：一个 batch（默认 5,000 行）只查一次 Redis，
        // 不再在读取循环里逐行查；读到一半被取消时，这个 buffer 不会暂存/发消息。
        checkReaderActive(task);
        long tCheck = System.nanoTime();
        int batchNo = batchMapper.maxBatchNo(task.getId()) + 1;
        int fromRow = rows.getFirst().rowNo();
        int toRow = rows.getLast().rowNo();

        StockSplit split = claimStock(tpl, rows);
        if (!split.soldOut().isEmpty()) {
            List<CouponTaskFail> fails = new ArrayList<>(split.soldOut().size());
            for (CouponTaskExcelService.Row row : split.soldOut()) {
                fails.add(fail(task, batchNo, row, CouponTaskFail.SOLD_OUT, "优惠券已发完"));
            }
            failMapper.insertBatch(fails);
        }
        if (split.staged().isEmpty()) {
            taskMapper.updateReadRow(task.getId(), lastRow);
            progress.markReadRow(task.getId(), lastRow);
            return;
        }
        long tStock = System.nanoTime();

        CouponTaskBatch batch = newBatch(task, batchNo, fromRow, toRow, split.staged().size());
        // 先 stage 再写台账：避免“台账已写、暂存没写”时重启重发空批次。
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
            throw new ReaderStopped();
        }
        if (progress.cancelled(task.getId())) throw new ReaderCancelled();
    }

    /** 按 Redis 余量决定这一批里哪些能发、哪些记“已发完”；Redis 不可用时全量走 DB 兜底。 */
    private StockSplit claimStock(CouponTemplate tpl, List<CouponTaskExcelService.Row> rows) {
        List<CouponTaskExcelService.Row> staged = new ArrayList<>(rows);
        long cache = stockService.deduct(tpl.getId(), rows.size());
        if (cache != 0) {
            return new StockSplit(staged, new ArrayList<>());
        }
        long remaining = stockService.remaining(tpl.getId());
        if (remaining > 0) {
            int canStage = (int) Math.min(remaining, rows.size());
            stockService.deduct(tpl.getId(), canStage);
            return new StockSplit(new ArrayList<>(rows.subList(0, canStage)),
                    new ArrayList<>(rows.subList(canStage, rows.size())));
        }
        if (remaining == 0) {
            staged.clear();
            return new StockSplit(staged, new ArrayList<>(rows));
        }
        // remaining < 0 时 Redis 不可用，按全量走 DB 兜底
        return new StockSplit(staged, new ArrayList<>());
    }

    private CouponTaskBatch newBatch(CouponTask task, int batchNo, int fromRow, int toRow, int userCount) {
        CouponTaskBatch batch = new CouponTaskBatch();
        batch.setId(IdWorker.getId());
        batch.setTaskId(task.getId());
        batch.setBatchNo(batchNo);
        batch.setFromRow(fromRow);
        batch.setToRow(toRow);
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

    /**
     * 崩溃在“批次已暂存/消息未确认”窗口时，先处理未完成批次：
     * - 暂存完整：补发消息，断点推进到该批 to_row；
     * - 暂存丢失/不完整：不能重发空批次，结算库存后把断点回退到该批 from_row 前，重读。
     */
    private void recoverPending(CouponTask task, CouponTemplate tpl) {
        Recovery recovery = new Recovery(task.getReadRow() == null ? 0 : task.getReadRow());
        for (CouponTaskBatch pending : batchMapper.selectPendingList(task.getId())) {
            recoverPendingBatch(task, pending, tpl, recovery);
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

    private void recoverPendingBatch(CouponTask task, CouponTaskBatch pending, CouponTemplate tpl,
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

    private CouponTaskFail fail(CouponTask task, int batchNo, CouponTaskExcelService.Row row,
                                String code, String reason) {
        CouponTaskFail f = new CouponTaskFail();
        f.setId(IdWorker.getId());
        f.setTaskId(task.getId());
        f.setRootTaskId(task.getRootTaskId());
        f.setMerchantId(task.getMerchantId());
        f.setBatchNo(batchNo);
        f.setUserId(row.userId());
        f.setRowNo(row.rowNo());
        f.setInputValue(String.valueOf(row.userId()));
        f.setReasonCode(code);
        f.setReason(reason);
        f.setAttemptCount(1);
        f.setStatus(CouponTaskFail.OPEN);
        return f;
    }

    private static long ms(long from, long to) {
        return (to - from) / 1_000_000;
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    /** 读取阶段的游标与缓冲；只在一次 execute 内使用。 */
    private static final class ReadState {

        private final int startRow;
        private final int checkpoint;
        private final List<CouponTaskExcelService.Row> buffer;
        private final Set<Long> seen = new HashSet<>();
        private int lastRow;

        private ReadState(CouponTask task, int batchSize) {
            this.checkpoint = task.getReadRow() == null ? 0 : task.getReadRow();
            this.startRow = task.getStartRow() == null ? 1 : task.getStartRow();
            this.buffer = new ArrayList<>(batchSize);
            this.lastRow = checkpoint;
        }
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

    /** 一批的库存切分：能发的和记“已发完”的。 */
    private record StockSplit(List<CouponTaskExcelService.Row> staged,
                              List<CouponTaskExcelService.Row> soldOut) {}

    private static final class ReaderCancelled extends RuntimeException {}

    private static final class ReaderStopped extends RuntimeException {}
}
