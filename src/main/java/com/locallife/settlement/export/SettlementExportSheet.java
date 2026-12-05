package com.locallife.settlement.export;

import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.service.MerchantSettlementService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 结算导出 Excel 的表头与行映射。
 * <p>
 * 同步导出（{@code GET /api/admin/settlements/export}）与异步任务
 * （{@code settlement_export_task}）共用这一份定义，避免两处列顺序、状态文案、
 * 佣金率精度各自漂移：两边导出的文件必须是同一口径。
 */
public final class SettlementExportSheet {

    public static final String SHEET_NAME = "settlements";

    /** 列依次为商家ID、商家名、结算日、核销笔数、核销金额、佣金率、佣金、应结金额、状态、打款时间。 */
    public static final List<List<String>> HEAD = List.of(
            List.of("商家ID"), List.of("商家名"), List.of("结算日"), List.of("核销笔数"),
            List.of("核销金额"), List.of("佣金率"), List.of("佣金"), List.of("应结金额"),
            List.of("状态"), List.of("打款时间"));

    private static final DateTimeFormatter CELL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private SettlementExportSheet() {}

    /** 一行数据；空值展示成空串或 0，与页面表格口径一致。 */
    public static List<Object> row(MerchantSettlementService.AdminSettlementRow row) {
        return List.of(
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
                row.paidAt() == null ? "" : row.paidAt().format(CELL_TIME));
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
