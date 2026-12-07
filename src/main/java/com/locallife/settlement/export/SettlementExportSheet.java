package com.locallife.settlement.export;

import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.service.AdminSettlementQueryService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
    public static List<Object> row(AdminSettlementQueryService.AdminSettlementRow row) {
        return List.of(
                textOrEmpty(row.merchantId()),
                textOrEmpty(row.merchantName()),
                dateText(row.periodDate()),
                countOrZero(row.orderCount()),
                amountOrZero(row.grossAmount()),
                percent(row.commissionRate()),
                amountOrZero(row.commissionAmount()),
                amountOrZero(row.netAmount()),
                payStatusText(row.status()),
                timeText(row.paidAt()));
    }

    /** 文本列：null 展示成空串；表格里不能出现 null 单元格。 */
    private static Object textOrEmpty(Object value) {
        return value == null ? "" : value;
    }

    /** 日期列：统一按 ISO 的 yyyy-MM-dd 文本导出，空值留空。 */
    private static String dateText(LocalDate periodDate) {
        return periodDate == null ? "" : periodDate.toString();
    }

    /** 计数列：null 按 0 导出。 */
    private static int countOrZero(Integer orderCount) {
        return orderCount == null ? 0 : orderCount;
    }

    /** 金额列：null 按 0 导出，保留库内精度。 */
    private static BigDecimal amountOrZero(BigDecimal amount) {
        return amount == null ? BigDecimal.ZERO : amount;
    }

    /** 状态列：只有已打款展示「已打款」，null 或未知状态与页面一致按待打款。 */
    private static String payStatusText(Integer status) {
        return status != null && status == MerchantSettlement.STATUS_PAID ? "已打款" : "待打款";
    }

    /** 打款时间列：yyyy-MM-dd HH:mm:ss，空值留空。 */
    private static String timeText(LocalDateTime paidAt) {
        return paidAt == null ? "" : paidAt.format(CELL_TIME);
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
