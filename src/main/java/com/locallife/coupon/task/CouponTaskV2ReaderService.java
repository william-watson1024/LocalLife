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
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || task.terminal()) return;
        if (task.getStatus() == CouponTask.PENDING) {
            if (taskMapper.markRunning(taskId) == 0) return;
            task = taskMapper.selectById(taskId);
        }
        if (task.getStatus() == null || task.getStatus() == CouponTask.CANCELLED) return;
        if (!progress.tryReaderLock(taskId)) {
            log.info("[定向发券V2] 已有读取者 taskId={}", taskId);
            return;
        }

        try {
            CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
            if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1
                    || !Integer.valueOf(3).equals(tpl.getSaleMode())) {
                taskMapper.fail(taskId, CouponTask.FAILED, "券模板不可用");
                return;
            }
            int remaining = Math.max(0, nvl(tpl.getTotalCount()) - nvl(tpl.getIssuedCount()));
            // 有在途批次时保留缓存里的预扣；没有在途批次时按 DB 余量重建，
            // 修正“stage 后、台账前”崩溃留下的重复扣减。
            if (batchMapper.selectPendingList(taskId).isEmpty()) {
                stockService.reset(tpl.getId(), remaining);
            } else {
                stockService.ensure(tpl.getId(), remaining);
            }

            recoverPending(task, tpl);
            task = taskMapper.selectById(taskId);
            int checkpoint = task.getReadRow() == null ? 0 : task.getReadRow();
            int startRow = task.getStartRow() == null ? 1 : task.getStartRow();
            List<CouponTaskExcelService.Row> buffer = new ArrayList<>(properties.getBatchSize());
            Set<Long> seen = new HashSet<>();
            int[] lastRow = new int[]{checkpoint};
            long tRead = System.nanoTime();
            log.info("[定向发券V2][profile] reader start taskId={} checkpoint={} startRow={}",
                    taskId, checkpoint, startRow);

            final CouponTask current = task;
            excelService.read(taskService.pathOf(task), row -> {
                if (row.rowNo() < startRow) {
                    seen.add(row.userId());
                    return;
                }
                if (row.rowNo() <= checkpoint) {
                    seen.add(row.userId());
                    return;
                }
                if (!seen.add(row.userId())) return;

                buffer.add(row);
                lastRow[0] = row.rowNo();
                if (buffer.size() >= properties.getBatchSize()) {
                    flush(current, tpl, new ArrayList<>(buffer), lastRow[0]);
                    buffer.clear();
                }
            });

            if (!buffer.isEmpty()) {
                flush(task, tpl, buffer, lastRow[0]);
            }
            log.info("[定向发券V2][profile] reader read-done taskId={} lastRow={} read={}ms",
                    taskId, lastRow[0], ms(tRead, System.nanoTime()));
            progress.markReaderDone(taskId);
            taskMapper.updateReadRow(taskId, lastRow[0]);
            publisher.publishEnd(task);
            log.info("[定向发券V2] 读取完成 taskId={} readRow={}", taskId, lastRow[0]);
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

    /**
     * 崩溃在“批次已暂存/消息未确认”窗口时，先处理未完成批次：
     * - 暂存完整：补发消息，断点推进到该批 to_row；
     * - 暂存丢失/不完整：不能重发空批次，结算库存后把断点回退到该批 from_row 前，重读。
     */
    private void recoverPending(CouponTask task, CouponTemplate tpl) {
        int maxRow = task.getReadRow() == null ? 0 : task.getReadRow();
        int rewindRow = 0;
        boolean abandoned = false;
        for (CouponTaskBatch pending : batchMapper.selectPendingList(task.getId())) {
            Set<String> members = progress.batchMembers(task.getId(), pending.getBatchNo());
            int expected = pending.getUserCount() == null ? 0 : pending.getUserCount();
            if (members.size() < expected) {
                if (settlementService.abandon(task, pending, tpl.getId())) {
                    abandoned = true;
                    rewindRow = rewindRow == 0
                            ? pending.getFromRow()
                            : Math.min(rewindRow, pending.getFromRow());
                }
                progress.deleteBatch(task.getId(), pending.getBatchNo());
                log.warn("[定向发券V2] 批次暂存缺失，回退重读 taskId={} batch={} expected={} actual={}",
                        task.getId(), pending.getBatchNo(), expected, members.size());
                continue;
            }
            if (expected > 0) {
                publisher.publishBatch(task, pending.getBatchNo(), expected,
                        pending.getFromRow(), pending.getToRow());
            }
            maxRow = Math.max(maxRow, pending.getToRow() == null ? 0 : pending.getToRow());
            log.info("[定向发券V2] 补发未完成批次 taskId={} batch={}",
                    task.getId(), pending.getBatchNo());
        }
        if (rewindRow > 0) {
            int target = Math.max((task.getStartRow() == null ? 1 : task.getStartRow()) - 1,
                    rewindRow - 1);
            taskMapper.setReadRow(task.getId(), target);
            progress.markReadRow(task.getId(), target);
        } else if (maxRow > 0) {
            taskMapper.updateReadRow(task.getId(), maxRow);
            progress.markReadRow(task.getId(), maxRow);
        }
        if (abandoned) {
            // 已放弃批次的预扣已经结算，按最新的 DB 余量重建缓存
            CouponTemplate latest = templateMapper.selectById(tpl.getId());
            if (latest == null) {
                stockService.clear(tpl.getId());
            } else {
                stockService.reset(latest.getId(),
                        Math.max(0, nvl(latest.getTotalCount()) - nvl(latest.getIssuedCount())));
            }
        }
    }

    private void flush(CouponTask task, CouponTemplate tpl,
                       List<CouponTaskExcelService.Row> rows, int lastRow) {
        if (rows.isEmpty()) return;
        long t0 = System.nanoTime();
        // 取消检查收敛到批次边界：一个 batch（默认 5,000 行）只查一次 Redis，
        // 不再在读取循环里逐行查；读到一半被取消时，这个 buffer 不会暂存/发消息。
        CouponTask latest = taskMapper.selectById(task.getId());
        if (latest == null || latest.getStatus() == null
                || latest.getStatus() != CouponTask.RUNNING) {
            throw new ReaderStopped();
        }
        if (progress.cancelled(task.getId())) throw new ReaderCancelled();
        long tCheck = System.nanoTime();
        int batchNo = batchMapper.maxBatchNo(task.getId()) + 1;
        int fromRow = rows.getFirst().rowNo();
        int toRow = rows.getLast().rowNo();

        List<CouponTaskExcelService.Row> staged = new ArrayList<>(rows);
        List<CouponTaskExcelService.Row> soldOut = new ArrayList<>();
        long cache = stockService.deduct(tpl.getId(), rows.size());
        if (cache == 0) {
            long remaining = stockService.remaining(tpl.getId());
            if (remaining > 0) {
                int canStage = (int) Math.min(remaining, rows.size());
                stockService.deduct(tpl.getId(), canStage);
                staged = new ArrayList<>(rows.subList(0, canStage));
                soldOut = new ArrayList<>(rows.subList(canStage, rows.size()));
            } else if (remaining == 0) {
                staged.clear();
                soldOut = new ArrayList<>(rows);
            }
            // remaining < 0 时 Redis 不可用，按全量走 DB 兜底
            if (remaining < 0) {
                staged = new ArrayList<>(rows);
            }
        }

        if (!soldOut.isEmpty()) {
            List<CouponTaskFail> fails = new ArrayList<>(soldOut.size());
            for (CouponTaskExcelService.Row row : soldOut) {
                fails.add(fail(task, batchNo, row, CouponTaskFail.SOLD_OUT, "优惠券已发完"));
            }
            failMapper.insertBatch(fails);
        }
        if (staged.isEmpty()) {
            taskMapper.updateReadRow(task.getId(), lastRow);
            progress.markReadRow(task.getId(), lastRow);
            return;
        }
        long tStock = System.nanoTime();

        CouponTaskBatch batch = new CouponTaskBatch();
        batch.setId(IdWorker.getId());
        batch.setTaskId(task.getId());
        batch.setBatchNo(batchNo);
        batch.setFromRow(fromRow);
        batch.setToRow(toRow);
        batch.setUserCount(staged.size());
        batch.setReservedCount(0);
        batch.setSuccessCount(0);
        batch.setReleasedCount(0);
        batch.setStatus(CouponTaskBatch.PENDING);

        // 先 stage 再写台账：避免“台账已写、暂存没写”时重启重发空批次。
        try {
            progress.stage(task.getId(), batchNo, staged);
        } catch (RuntimeException e) {
            progress.deleteBatch(task.getId(), batchNo);
            stockService.restore(tpl.getId(), staged.size());
            throw e;
        }
        long tStage = System.nanoTime();

        try {
            batchMapper.insert(batch);
        } catch (RuntimeException e) {
            progress.deleteBatch(task.getId(), batchNo);
            stockService.restore(tpl.getId(), staged.size());
            throw e;
        }
        long tLedger = System.nanoTime();

        try {
            publisher.publishBatch(task, batchNo, staged.size(), fromRow, toRow);
        } catch (RuntimeException e) {
            batch.setStatus(CouponTaskBatch.FAILED);
            batchMapper.updateById(batch);
            progress.deleteBatch(task.getId(), batchNo);
            stockService.restore(tpl.getId(), staged.size());
            throw e;
        }
        long tPublish = System.nanoTime();

        taskMapper.updateReadRow(task.getId(), lastRow);
        progress.markReadRow(task.getId(), lastRow);
        progress.refreshReaderLock(task.getId());
        long tRow = System.nanoTime();
        log.info("[定向发券V2][profile] reader batch={} users={} check={}ms stock={}ms stage={}ms ledger={}ms publish={}ms row={}ms total={}ms",
                batchNo, staged.size(), ms(t0, tCheck), ms(tCheck, tStock), ms(tStock, tStage),
                ms(tStage, tLedger), ms(tLedger, tPublish), ms(tPublish, tRow), ms(t0, tRow));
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

    private static final class ReaderCancelled extends RuntimeException {}
    private static final class ReaderStopped extends RuntimeException {}
}
