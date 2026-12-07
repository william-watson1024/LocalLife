package com.locallife.settlement.service;

import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelWriter;
import com.alibaba.excel.write.metadata.WriteSheet;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.settlement.entity.SettlementExportTask;
import com.locallife.settlement.export.SettlementExportSheet;
import com.locallife.settlement.mapper.SettlementExportTaskMapper;
import com.locallife.settlement.support.SettlementExportDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 结算导出的后台 worker：领取待处理任务 → 分页导出 → 回写完成/失败。
 * <p>
 * 为什么不在请求线程里导出：同步导出要把全部匹配账单查进内存再写 Excel，账单多时会长时间
 * 占住 Tomcat 线程和数据库连接。这里把重活挪到定时 worker：
 * <ul>
 *   <li>worker 用条件 UPDATE（0 → 1）领取，多实例不会重复执行同一条任务；</li>
 *   <li>按 {@code (period_date, id)} keyset 分页读库，每页追加写进同一个 ExcelWriter，
 *       内存里只有一页数据；</li>
 *   <li>成功后写 row_count / file_name / file_path / finished_at，异常写 error_message（截断 500）。</li>
 * </ul>
 * 任务元数据（创建/查询/下载校验）在 {@link SettlementExportTaskService}，
 * 查询与导出目录规则分别在 {@link AdminSettlementQueryService} / {@link SettlementExportDirectory}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementExportWorker {

    /** error_message 列宽 500，超长直接截断，避免整条 UPDATE 失败。 */
    private static final int MAX_ERROR_LENGTH = 500;
    /** 单页上限：配置写成很大的值也不会一次把内存打满。 */
    private static final int MAX_BATCH_SIZE = 5000;

    private final SettlementExportTaskMapper taskMapper;
    private final AdminSettlementQueryService settlementQueryService;
    private final SettlementExportDirectory exportDirectory;

    /** 单页查库行数；每页写入同一个 ExcelWriter，不会全量加载。 */
    @Value("${settlement.export-task.batch-size:2000}")
    private int batchSize;

    /** 启动补偿阈值：处理中超这么多分钟没有更新，视为进程中断遗留，重置为待处理。 */
    @Value("${settlement.export-task.stale-minutes:30}")
    private int staleMinutes;

    /**
     * worker 的一轮：领一条待处理任务并执行。
     *
     * @return true 表示这一轮真的处理了一条任务
     */
    public boolean runOnce() {
        SettlementExportTask next = taskMapper.selectNextPending();
        if (next == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (taskMapper.claim(next.getId(), now) == 0) {
            // 另一个实例刚好抢先领取，这一轮什么都不做，等下一轮
            log.debug("[结算导出] 任务已被其它实例领取 taskNo={}", next.getTaskNo());
            return false;
        }
        process(next);
        return true;
    }

    /**
     * 启动补偿：把长时间停在「处理中」的任务放回「待处理」。
     * 进程崩溃/重启会留下 status=1 的孤儿任务；只重置超过 {@code stale-minutes} 分钟没有更新的行，
     * 避免抢走另一个实例正在正常执行的任务（执行中的任务每轮不会更新，所以阈值要留足）。
     */
    public int resetStaleTasks() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime before = now.minusMinutes(Math.max(1, staleMinutes));
        int reset = taskMapper.resetStaleRunning(before, now);
        if (reset > 0) {
            log.warn("[结算导出] 启动重置 {} 条处理中超时任务为待处理", reset);
        }
        return reset;
    }

    private void process(SettlementExportTask task) {
        String fileName = exportDirectory.fileName(task.getTaskNo(), LocalDateTime.now());
        Path file = exportDirectory.resolve(fileName);
        int rows;
        try {
            Files.createDirectories(file.getParent());
            rows = writeExcel(task, file);
        } catch (RuntimeException | IOException e) {
            deleteQuietly(file);
            markFailed(task, e);
            return;
        }

        LocalDateTime finishedAt = LocalDateTime.now();
        int affected = taskMapper.update(null, new LambdaUpdateWrapper<SettlementExportTask>()
                .eq(SettlementExportTask::getId, task.getId())
                .eq(SettlementExportTask::getStatus, SettlementExportTask.STATUS_RUNNING)
                .set(SettlementExportTask::getStatus, SettlementExportTask.STATUS_DONE)
                .set(SettlementExportTask::getRowCount, rows)
                .set(SettlementExportTask::getFileName, fileName)
                .set(SettlementExportTask::getFilePath, file.toString())
                .set(SettlementExportTask::getFinishedAt, finishedAt)
                .set(SettlementExportTask::getUpdatedAt, finishedAt));
        if (affected == 0) {
            // 导出期间任务被启动补偿重置过（1 → 0）：删掉这次生成的文件，避免留下没人认领的孤儿文件
            deleteQuietly(file);
            log.warn("[结算导出] 任务状态已变化，本次文件已删除 taskNo={}", task.getTaskNo());
            return;
        }
        log.info("[结算导出] 完成 taskNo={} rows={} file={}", task.getTaskNo(), rows, file);
    }

    /**
     * 分页读库 + 流式写同一个 ExcelWriter/WriteSheet。
     * <p>
     * 用 keyset（上一页最后一行的 period_date + id）翻页，而不是 {@code selectPage}：
     * 分页插件的 {@code maxLimit=100} 会把 2000 悄悄压成 100，调用方按「不满一页」判断结束
     * 会把导出截断；keyset 也不受 OFFSET 漂移影响（导出期间新写入的账单只会排在游标之前）。
     */
    private int writeExcel(SettlementExportTask task, Path file) {
        int size = Math.max(1, Math.min(batchSize, MAX_BATCH_SIZE));
        int rows = 0;
        LocalDate cursorDate = null;
        Long cursorId = null;

        ExcelWriter writer = EasyExcel.write(file.toFile()).head(SettlementExportSheet.HEAD).build();
        try {
            WriteSheet sheet = EasyExcel.writerSheet(SettlementExportSheet.SHEET_NAME).build();
            while (true) {
                List<AdminSettlementQueryService.AdminSettlementRow> page = settlementQueryService.adminExportBatch(
                        new SettlementExportQuery(task.getMerchantId(), task.getStatusFilter(),
                                task.getPeriodDate(), cursorDate, cursorId, size));
                if (page.isEmpty()) {
                    break;
                }
                writer.write(page.stream().map(SettlementExportSheet::row).toList(), sheet);
                rows += page.size();

                AdminSettlementQueryService.AdminSettlementRow last = page.get(page.size() - 1);
                cursorDate = last.periodDate();
                cursorId = last.id();
                // period_date / id 都是 NOT NULL，拿不到游标说明数据异常，停止翻页避免死循环
                if (cursorDate == null || cursorId == null || page.size() < size) {
                    break;
                }
            }
        } finally {
            writer.finish();
        }
        return rows;
    }

    private void markFailed(SettlementExportTask task, Exception e) {
        String message = truncate(errorMessage(e), MAX_ERROR_LENGTH);
        LocalDateTime finishedAt = LocalDateTime.now();
        try {
            taskMapper.update(null, new LambdaUpdateWrapper<SettlementExportTask>()
                    .eq(SettlementExportTask::getId, task.getId())
                    .eq(SettlementExportTask::getStatus, SettlementExportTask.STATUS_RUNNING)
                    .set(SettlementExportTask::getStatus, SettlementExportTask.STATUS_FAILED)
                    .set(SettlementExportTask::getErrorMessage, message)
                    .set(SettlementExportTask::getFinishedAt, finishedAt)
                    .set(SettlementExportTask::getUpdatedAt, finishedAt));
        } catch (RuntimeException updateError) {
            // 连失败状态都写不进去时只记日志：下一轮的启动补偿/人工重跑兜底
            log.error("[结算导出] 标记失败状态也失败 taskNo={}", task.getTaskNo(), updateError);
        }
        log.error("[结算导出] 失败 taskNo={} reason={}", task.getTaskNo(), message, e);
    }

    private static String errorMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static String truncate(String message, int max) {
        if (message == null) {
            return null;
        }
        return message.length() <= max ? message : message.substring(0, max);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 删不掉就留在导出目录里，交给人工/系统清理
        }
    }
}
