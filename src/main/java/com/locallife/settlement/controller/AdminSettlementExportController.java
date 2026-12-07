package com.locallife.settlement.controller;

import com.alibaba.excel.EasyExcel;
import com.locallife.common.security.AdminGuard;
import com.locallife.settlement.export.SettlementExportSheet;
import com.locallife.settlement.service.AdminSettlementQueryService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 平台后台结算账单的同步导出（保留兼容）。
 * <p>
 * {@code GET /api/admin/settlements/export}：过滤条件与列表接口完全一致，在请求线程里查全部
 * 匹配行（不分页）再写 Excel，账单多时会长时间占用请求线程与数据库连接；账单量大的场景请改用
 * {@link AdminSettlementExportTaskController} 的异步任务。列定义与异步任务共用
 * {@link SettlementExportSheet}，两边导出的文件口径一致。
 */
@RestController
@RequestMapping("/api/admin/settlements")
@RequiredArgsConstructor
public class AdminSettlementExportController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final AdminGuard adminGuard;
    private final AdminSettlementQueryService settlementQueryService;

    /** 同步导出结算账单：查询全部匹配行后写 xlsx，响应头与列定义保持原有口径。 */
    @GetMapping("/export")
    public void export(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate date,
            HttpServletResponse response) throws IOException {
        adminGuard.require();
        List<AdminSettlementQueryService.AdminSettlementRow> rows =
                settlementQueryService.adminExportRows(merchantId, status, date);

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
}
