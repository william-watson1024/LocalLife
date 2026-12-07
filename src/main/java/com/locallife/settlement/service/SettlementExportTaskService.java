package com.locallife.settlement.service;

import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelWriter;
import com.alibaba.excel.write.metadata.WriteSheet;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.entity.SettlementExportTask;
import com.locallife.settlement.export.SettlementExportSheet;
import com.locallife.settlement.mapper.SettlementExportTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 结算导出异步任务：创建、查询、下载，以及 worker 侧的「领取 → 导出 → 完成/失败」。
 * <p>
 * 为什么不在请求线程里导出：原来的 {@code GET /api/admin/settlements/export} 要一次性
 * 把全部匹配账单查进内存再写 Excel，账单多时会长时间占住 Tomcat 线程和数据库连接。
 * 这里把重活挪到定时 worker：
 * <ul>
 *   <li>创建只插一条 status=0 的任务，请求立即返回 taskNo；</li>
 *   <li>worker 用条件 UPDATE（0 → 1）领取，多实例不会重复执行同一条任务；</li>
 *   <li>按 {@code (period_date, id)} keyset 分页读库，每页追加写进同一个 ExcelWriter，
 *       内存里只有一页数据；</li>
 *   <li>成功后写 row_count / file_name / file_path / finished_at，异常写 error_message（截断 500）。</li>
 * </ul>
 * 任务只由管理员创建，文件不自动清理（系统临时目录可能被清理，下载时会返回 404 让前端重跑）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementExportTaskService {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    /** error_message 列宽 500，超长直接截断，避免整条 UPDATE 失败。 */
    private static final int MAX_ERROR_LENGTH = 500;
    /** 单页上限：配置写成很大的值也不会一次把内存打满。 */
    private static final int MAX_BATCH_SIZE = 5000;

    private final SettlementExportTaskMapper taskMapper;
    private final MerchantSettlementService settlementService;

    /** 导出目录：默认在系统临时目录下，容器/系统清理后旧任务下载会 404。 */
    @Value("${settlement.export-dir:${java.io.tmpdir}/locallife-settlement-exports}")
    private String exportDir;

    /** 单页查库行数；每页写入同一个 ExcelWriter，不会全量加载。 */
    @Value("${settlement.export-task.batch-size:2000}")
    private int batchSize;

    /** 启动补偿阈值：处理中超这么多分钟没有更新，视为进程中断遗留，重置为待处理。 */
    @Value("${settlement.export-task.stale-minutes:30}")
    private int staleMinutes;

    /** 创建结果：只回 taskNo 和初始状态，前端拿 taskNo 轮询。 */
    public record CreateResult(String taskNo, Integer status) {}

    /** 任务视图：不包含服务端 file_path。 */
    public record TaskView(
            String taskNo,
            Long merchantId,
            Integer statusFilter,
            LocalDate periodDate,
            Integer status,
            Integer rowCount,
            String errorMessage,
            String fileName,
            LocalDateTime createdAt,
            LocalDateTime finishedAt) {}

    /** 下载文件：路径已校验在导出目录内，由 controller 负责写响应头/复制流。 */
    public record DownloadFile(Path path, String fileName) {}

    /**
     * 创建导出任务。过滤条件与列表接口一致，创建时只做参数校验，不查账单表。
     *
     * @param adminId    创建人；由 controller 从 {@code AdminContext} 取，不接受前端传
     * @param merchantId 商家 id，null 表示全部
     * @param status     账单状态 0 待打款 / 1 已打款，null 表示全部
     * @param periodDate 结算日，null 表示全部
     */
    public CreateResult create(Long adminId, Long merchantId, Integer status, LocalDate periodDate) {
        if (adminId == null) {
            throw new BizException(ResultCode.FORBIDDEN, "需要管理员权限");
        }
        requireSettlementStatus(status);

        SettlementExportTask task = new SettlementExportTask();
        // 与定向发券任务同样的约定：业务号 = 前缀 + 雪花 id，唯一且不依赖自增主键
        task.setTaskNo("SE" + IdWorker.getId());
        task.setAdminId(adminId);
        task.setMerchantId(merchantId);
        task.setStatusFilter(status);
        task.setPeriodDate(periodDate);
        task.setStatus(SettlementExportTask.STATUS_PENDING);
        taskMapper.insert(task);

        log.info("[结算导出] 创建任务 taskNo={} adminId={} merchantId={} status={} periodDate={}",
                task.getTaskNo(), adminId, merchantId, status, periodDate);
        return new CreateResult(task.getTaskNo(), task.getStatus());
    }

    /** 单个任务详情；不存在时 404。 */
    public TaskView view(String taskNo) {
        return toView(requireTask(taskNo));
    }

    /**
     * 任务列表：超管看全部，其他管理员只看自己创建的；按创建时间倒序。
     * 表里只有管理端触发的导出任务，量级很小，没有单独加 admin_id 索引。
     */
    public PageResult<TaskView> page(Long adminId, boolean all, PageQuery query) {
        IPage<SettlementExportTask> result = taskMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<SettlementExportTask>()
                        .eq(!all, SettlementExportTask::getAdminId, adminId)
                        .orderByDesc(SettlementExportTask::getCreatedAt)
                        .orderByDesc(SettlementExportTask::getId));

        Page<TaskView> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(this::toView).toList());
        return PageResult.of(out);
    }

    /**
     * 下载前校验：任务必须已完成，文件必须还在导出目录内。
     * 只返回路径与文件名，响应头与文件流由 controller 处理。
     */
    public DownloadFile download(String taskNo) {
        SettlementExportTask task = requireTask(taskNo);
        if (task.getStatus() == null || task.getStatus() != SettlementExportTask.STATUS_DONE) {
            throw new BizException(ResultCode.BIZ_ERROR, "任务尚未完成，暂不能下载");
        }
        Path file = storedFile(task.getFilePath());
        if (file == null || !Files.isRegularFile(file)) {
            throw new BizException(ResultCode.NOT_FOUND, "导出文件不存在或已被清理，请重新创建导出任务");
        }
        String fileName = task.getFileName() == null ? file.getFileName().toString() : task.getFileName();
        return new DownloadFile(file, fileName);
    }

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

    /** 导出目录的绝对路径；下载校验也用它做前缀判断。 */
    private Path exportDirPath() {
        return Paths.get(exportDir).toAbsolutePath().normalize();
    }

    private void process(SettlementExportTask task) {
        String fileName = buildFileName(task.getTaskNo(), LocalDateTime.now());
        Path file = exportDirPath().resolve(fileName);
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
                List<MerchantSettlementService.AdminSettlementRow> page = settlementService.adminExportBatch(
                        new SettlementExportQuery(task.getMerchantId(), task.getStatusFilter(),
                                task.getPeriodDate(), cursorDate, cursorId, size));
                if (page.isEmpty()) {
                    break;
                }
                writer.write(page.stream().map(SettlementExportSheet::row).toList(), sheet);
                rows += page.size();

                MerchantSettlementService.AdminSettlementRow last = page.get(page.size() - 1);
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

    private SettlementExportTask requireTask(String taskNo) {
        if (taskNo == null || taskNo.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少任务号");
        }
        SettlementExportTask task = taskMapper.selectOne(new LambdaQueryWrapper<SettlementExportTask>()
                .eq(SettlementExportTask::getTaskNo, taskNo));
        if (task == null) {
            throw new BizException(ResultCode.NOT_FOUND, "导出任务不存在");
        }
        return task;
    }

    /**
     * 只认导出目录内的文件路径：数据库里的路径由本服务写入，仍然做一次前缀校验，
     * 防止历史脏数据或手工改库把任意文件带进下载响应。
     */
    private Path storedFile(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        try {
            Path path = Paths.get(rawPath).toAbsolutePath().normalize();
            return path.startsWith(exportDirPath()) ? path : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String buildFileName(String taskNo, LocalDateTime now) {
        return "结算账单-" + now.format(FILE_TIME) + "-" + taskNo + ".xlsx";
    }

    private static void requireSettlementStatus(Integer status) {
        if (status != null && status != MerchantSettlement.STATUS_UNPAID
                && status != MerchantSettlement.STATUS_PAID) {
            throw new BizException(ResultCode.PARAM_ERROR, "status 只支持 0（待打款）或 1（已打款）");
        }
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

    private TaskView toView(SettlementExportTask task) {
        return new TaskView(
                task.getTaskNo(),
                task.getMerchantId(),
                task.getStatusFilter(),
                task.getPeriodDate(),
                task.getStatus(),
                task.getRowCount(),
                task.getErrorMessage(),
                task.getFileName(),
                task.getCreatedAt(),
                task.getFinishedAt());
    }
}
