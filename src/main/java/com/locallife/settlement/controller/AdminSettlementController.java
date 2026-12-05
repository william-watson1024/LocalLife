package com.locallife.settlement.controller;

import com.alibaba.excel.EasyExcel;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.service.MerchantSettlementService;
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
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 平台后台结算账单：全平台列表、导出、手动补生成、人工标记已打款（单条/批量）。
 * <p>
 * 只做记账，不接真实分账/打款：标「已打款」只改 status 和 paid_at，
 * 不调用支付渠道、不产生资金流水。
 */
@RestController
@RequestMapping("/api/admin/settlements")
@RequiredArgsConstructor
public class AdminSettlementController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter CELL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record PayBatchReq(List<Long> ids) {}

    private final AdminGuard adminGuard;
    private final MerchantSettlementService settlementService;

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
     * 导出结算账单：过滤条件与列表接口完全一致，导出全部匹配行（不分页）。
     * <p>
     * 列依次为商家ID、商家名、结算日、核销笔数、核销金额、佣金率、佣金、应结金额、状态、打款时间；
     * 佣金率按百分比展示，状态用中文，打款时间空表示尚未打款。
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

        List<List<String>> head = List.of(
                List.of("商家ID"), List.of("商家名"), List.of("结算日"), List.of("核销笔数"),
                List.of("核销金额"), List.of("佣金率"), List.of("佣金"), List.of("应结金额"),
                List.of("状态"), List.of("打款时间"));
        List<List<Object>> data = new ArrayList<>(rows.size());
        for (MerchantSettlementService.AdminSettlementRow row : rows) {
            data.add(List.<Object>of(
                    row.merchantId() == null ? "" : row.merchantId(),
                    row.merchantName() == null ? "" : row.merchantName(),
                    row.periodDate() == null ? "" : row.periodDate().toString(),
                    row.orderCount() == null ? 0 : row.orderCount(),
                    row.grossAmount() == null ? BigDecimal.ZERO : row.grossAmount(),
                    percent(row.commissionRate()),
                    row.commissionAmount() == null ? BigDecimal.ZERO : row.commissionAmount(),
                    row.netAmount() == null ? BigDecimal.ZERO : row.netAmount(),
                    row.status() != null && row.status() == MerchantSettlement.STATUS_PAID
                            ? "已打款" : "待打款",
                    row.paidAt() == null ? "" : row.paidAt().format(CELL_TIME)));
        }
        EasyExcel.write(response.getOutputStream()).head(head).sheet("settlements").doWrite(data);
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

    /** 佣金率库内是 0-1 的小数，导出按页面口径展示成两位小数的百分比。 */
    private static String percent(BigDecimal rate) {
        if (rate == null) {
            return "";
        }
        return rate.multiply(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.HALF_UP)
                .toPlainString() + "%";
    }
}
