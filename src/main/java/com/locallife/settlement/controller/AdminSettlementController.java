package com.locallife.settlement.controller;

import com.alibaba.excel.EasyExcel;
import com.locallife.common.security.AdminContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.export.SettlementExportSheet;
import com.locallife.settlement.service.MerchantSettlementService;
import com.locallife.settlement.service.SettlementExportTaskService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 平台后台结算账单：全平台列表、导出（同步 + 异步任务）、手动补生成、人工标记已打款（单条/批量）。
 * <p>
 * 只做记账，不接真实分账/打款：标「已打款」只改 status 和 paid_at，
 * 不调用支付渠道、不产生资金流水。
 * <p>
 * 导出有两条路径：
 * <ul>
 *   <li>{@code GET /export}：同步导出，保留兼容；请求线程里查全部行再写 Excel，账单多时慢；</li>
 *   <li>{@code POST /export-tasks} + {@code GET /export-tasks/{taskNo}} + {@code /download}：
 *       异步任务，创建后由后台 worker 分页导出，前端轮询再下载。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/settlements")
@RequiredArgsConstructor
public class AdminSettlementController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** 异步导出任务的创建参数：三个过滤条件与列表接口一致，都可选。 */
    public record ExportTaskReq(Long merchantId, Integer status, LocalDate date) {}

    public record PayBatchReq(List<Long> ids) {}

    private final AdminGuard adminGuard;
    private final MerchantSettlementService settlementService;
    private final SettlementExportTaskService exportTaskService;

    /** 账单列表：merchantId / status（0待打款 1已打款）/ date（结算日 yyyy-MM-dd）均可选。 */
    @GetMapping
    public R<PageResult<MerchantSettlementService.AdminSettlementRow>> list(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate date,
            PageQuery page) {
        adminGuard.require();
        return R.ok(settlementService.adminList(merchantId, status, date, page));
    }

    /**
     * 同步导出结算账单：过滤条件与列表接口完全一致，导出全部匹配行（不分页）。
     * <p>
     * 保留是为了兼容现有前端；账单量大的场景请改用异步任务。列定义与异步任务共用
     * {@link SettlementExportSheet}，两边导出的文件口径一致。
     */
    @GetMapping("/export")
    public void export(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate date,
            HttpServletResponse response) throws IOException {
        adminGuard.require();
        List<MerchantSettlementService.AdminSettlementRow> rows =
                settlementService.adminExportRows(merchantId, status, date);

        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("utf-8");
        String filename = URLEncoder.encode("结算账单-" + LocalDateTime.now().format(FILE_TIME) + ".xlsx",
                StandardCharsets.UTF_8).replace("+", "%20");
        response.setHeader("Content-Disposition", "attachment;filename*=UTF-8''" + filename);

        EasyExcel.write(response.getOutputStream())
                .head(SettlementExportSheet.HEAD)
                .sheet(SettlementExportSheet.SHEET_NAME)
                .doWrite(rows.stream().map(SettlementExportSheet::row).toList());
    }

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

    /**
     * 手动补生成指定结算日的账单，便于历史补账与验收。
     * 不传 date 默认昨天；已存在的账单（含已打款）跳过，不会被覆盖。
     */
    @PostMapping("/generate")
    public R<MerchantSettlementService.GenerateResult> generate(
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate date) {
        adminGuard.require();
        LocalDate periodDate = date == null ? LocalDate.now().minusDays(1) : date;
        return R.ok(settlementService.generateFor(periodDate));
    }

    /**
     * 标记已打款：条件更新 0 → 1 并写 paid_at；账单不存在或已打款时返回 BIZ_ERROR。
     * 不做真实资金划转。
     */
    @PostMapping("/{id}/pay")
    public R<MerchantSettlement> pay(@PathVariable Long id) {
        adminGuard.require();
        return R.ok(settlementService.pay(id));
    }

    /**
     * 批量标记已打款：body {@code {"ids":[1,2,3]}}，去重后 1–200 条。
     * <p>
     * 只更新 status = 0 的账单，已打款或不存在的 id 计入 skipped，不会让整批失败；
     * 返回 {@code {paid, skipped}}。不做真实资金划转。
     */
    @PostMapping("/pay-batch")
    public R<MerchantSettlementService.PayBatchResult> payBatch(
            @RequestBody(required = false) PayBatchReq req) {
        adminGuard.require();
        return R.ok(settlementService.payBatch(req == null ? null : req.ids()));
    }
}
