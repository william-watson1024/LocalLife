package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.entity.SettlementExportTask;
import com.locallife.settlement.mapper.SettlementExportTaskMapper;
import com.locallife.settlement.support.SettlementExportDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 结算导出异步任务的元数据：创建、查询、列表与下载前校验。
 * <p>
 * 重活（领取任务、分页读库、写 Excel、回写完成/失败）在 {@code SettlementExportWorker}，
 * 这里只维护 {@code settlement_export_task} 的任务记录和下载前置条件：
 * <ul>
 *   <li>创建只插一条 status=0 的任务，请求立即返回 taskNo；</li>
 *   <li>任务列表超管看全部，其他管理员只看自己创建的；</li>
 *   <li>下载必须 status=2（完成）且文件仍在导出目录内，文件被清理时返回 404 业务错误。</li>
 * </ul>
 * 导出目录与文件名规则在 {@link SettlementExportDirectory}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementExportTaskService {

    private final SettlementExportTaskMapper taskMapper;
    private final SettlementExportDirectory exportDirectory;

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
        Path file = exportDirectory.storedFile(task.getFilePath());
        if (file == null || !Files.isRegularFile(file)) {
            throw new BizException(ResultCode.NOT_FOUND, "导出文件不存在或已被清理，请重新创建导出任务");
        }
        String fileName = task.getFileName() == null ? file.getFileName().toString() : task.getFileName();
        return new DownloadFile(file, fileName);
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

    private static void requireSettlementStatus(Integer status) {
        if (status != null && status != MerchantSettlement.STATUS_UNPAID
                && status != MerchantSettlement.STATUS_PAID) {
            throw new BizException(ResultCode.PARAM_ERROR, "status 只支持 0（待打款）或 1（已打款）");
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
