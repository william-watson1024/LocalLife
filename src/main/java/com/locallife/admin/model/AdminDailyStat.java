package com.locallife.admin.model;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 管理端看板趋势的按日聚合投影。
 * <p>
 * 不是实体、不对应表：只承接 {@code AdminDashboardMapper} 三条按 {@code DATE(...)}
 * 分组的查询结果（支付、核销、退款各一条）。同一日期可能只出现在其中一条结果里，
 * 由 Service 按日期合并并补 0，所以这里除 {@link #statDate} 外的字段都允许为 null。
 */
@Data
public class AdminDailyStat {

    /** 统计日期：SQL 里由 DATE(paid_at) / DATE(verified_at) / DATE(refunded_at) 得到 */
    private LocalDate statDate;
    /** 当日已支付订单数 */
    private Long paidOrders;
    /** 当日 GMV */
    private BigDecimal gmv;
    /** 当日已核销订单数 */
    private Long verifiedOrders;
    /** 当日核销金额 */
    private BigDecimal verifiedAmount;
    /** 当日退款完成金额 */
    private BigDecimal refundAmount;
}
