package com.locallife.admin.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 管理端看板的聚合投影。
 * <p>
 * 不是实体、不对应表：只承接 {@code AdminDashboardMapper} 里几条 COUNT/SUM 的结果。
 * 不同查询只填自己那一组字段，未参与查询的字段保持 null，由 Service 统一兜成 0；
 * 这样三张表（订单读模型、核销读模型、结算账单）的聚合可以共用一个投影类，
 * 不必为每个查询单独建 DTO。
 * <p>
 * 金额字段仍用包装类型：SQL 里已经 COALESCE 成 0，但驱动在无匹配行时仍可能返回 null。
 */
@Data
public class AdminDashboardStats {

    // ===== merchant_order：累计与今日 =====
    /** 累计 GMV：已支付订单的 pay_amount 合计 */
    private BigDecimal gmv;
    /** 累计已支付订单数 */
    private Long paidOrders;
    /** 累计退款单数：refund_status 非空（含退款失败/需人工/人工确认退款） */
    private Long refundOrders;
    /** 累计退款金额：只计已退款终态（refund_status = 1 渠道退款 / 5 人工确认退款）的 pay_amount */
    private BigDecimal refundAmount;
    /** 今日 GMV：按 paid_at 落到今天 */
    private BigDecimal todayGmv;
    /** 今日已支付订单数 */
    private Long todayPaidOrders;
    /** 今日退款完成金额：已退款终态（1/5）按 refunded_at 落到今天 */
    private BigDecimal todayRefundAmount;
    /** 待人工退款单数：refund_status = 4（PaymentRefund.MANUAL） */
    private Long pendingRefundCount;

    // ===== merchant_verification：累计与今日 =====
    /** 累计已核销订单数 */
    private Long verifiedOrders;
    /** 累计核销金额：SUM(pay_amount) */
    private BigDecimal verifiedAmount;
    /** 今日已核销订单数 */
    private Long todayVerifiedOrders;

    // ===== merchant_settlement：待打款 =====
    /** 待打款应结金额：status = 0 的 net_amount 合计 */
    private BigDecimal pendingSettlementAmount;
    /** 待打款账单数：status = 0 */
    private Long pendingSettlementCount;
}
