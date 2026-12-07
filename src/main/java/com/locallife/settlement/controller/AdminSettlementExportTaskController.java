package com.locallife.settlement.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminContext;
import com.locallife.common.security.AdminGuard;
import com.locallife.settlement.service.SettlementExportTaskService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;

/**
 * 平台后台结算导出的异步任务接口：创建、查询、列表与下载。
 * <p>
 * 创建只插一条任务并立即返回 taskNo，实际导出由后台 worker 完成；前端拿 taskNo 轮询，
 * 完成后再下载。路径前缀与同步导出、账单操作接口一致（{@code /api/admin/settlements}），
 * 由本 controller 单独承载 {@code /export-tasks} 一组用例。
 */
@RestController
@RequestMapping("/api/admin/settlements")
@RequiredArgsConstructor
public class AdminSettlementExportTaskController {

    /** 异步导出任务的创建参数：三个过滤条件与列表接口一致，都可选。 */
    public record ExportTaskReq(Long merchantId, Integer status, LocalDate date) {}

    private final AdminGuard adminGuard;
    private final SettlementExportTaskService exportTaskService;

    /**
     * 创建异步导出任务：立即返回 {@code {taskNo, status}}，实际导出在后台 worker 里做。
     * <p>
     * body {@code {"merchantId":1,"status":0,"date":"2026-12-01"}}，三个字段都可选，
     * 口径与列表接口一致。任务状态：0待处理 1处理中 2完成 3失败。
     */
    @PostMapping("/export-tasks")
    public R<SettlementExportTaskService.CreateResult> createExportTask(
            @RequestBody(required = false) ExportTaskReq req) {
        adminGuard.require();
        ExportTaskReq body = req == null ? new ExportTaskReq(null, null, null) : req;
        return R.ok(exportTaskService.create(AdminContext.adminId(),
                body.merchantId(), body.status(), body.date()));
    }

    /** 任务状态：返回 status / rowCount / errorMessage / fileName，不返回服务端 file_path。 */
    @GetMapping("/export-tasks/{taskNo}")
    public R<SettlementExportTaskService.TaskView> exportTask(@PathVariable String taskNo) {
        adminGuard.require();
        return R.ok(exportTaskService.view(taskNo));
    }

    /** 任务列表：超管看全部，其他管理员只看自己创建的；按创建时间倒序。 */
    @GetMapping("/export-tasks")
    public R<PageResult<SettlementExportTaskService.TaskView>> exportTasks(PageQuery page) {
        adminGuard.require();
        return R.ok(exportTaskService.page(AdminContext.adminId(), AdminContext.isSuper(), page));
    }

    /**
     * 下载导出文件：只有 status=2（完成）且文件还在导出目录内时才返回 xlsx；
     * 文件被系统/容器清理后返回 404 业务错误，前端应提示重新创建任务。
     */
    @GetMapping("/export-tasks/{taskNo}/download")
    public void downloadExportTask(@PathVariable String taskNo, HttpServletResponse response)
            throws IOException {
        adminGuard.require();
        SettlementExportTaskService.DownloadFile file = exportTaskService.download(taskNo);

        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("utf-8");
        String filename = URLEncoder.encode(file.fileName(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        response.setHeader("Content-Disposition", "attachment;filename*=UTF-8''" + filename);
        Files.copy(file.path(), response.getOutputStream());
    }
}
