package com.locallife.admin.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 管理端商家详情的统计投影。
 * <p>
 * 不是实体、不对应表：只承接 {@code AdminMerchantMapper} 里几条 COUNT/SUM 的结果。
 * 不同查询只填自己那一组字段，未参与查询的字段保持 null，由 Service 统一兜成 0；
 * 这样商品、员工、券、订单读模型、核销读模型、结算账单六张表的聚合可以共用一个投影类。
 * <p>
 * 所有统计都按 {@code merchant_id} 过滤，且只扫默认库单表，不广播 {@code orders} 分片。
 * 金额字段仍用包装类型：SQL 里已经 COALESCE 成 0，但驱动在无匹配行时仍可能返回 null。
 */
@Data
public class AdminMerchantStats {

    // ===== product：店内套餐 =====
    /** 商品总数：含已下架 */
    private Long productCount;
    /** 在售商品数：product.status = 1 */
    private Long onShelfCount;

    // ===== merchant_staff：员工账号 =====
    /** 员工数：含禁用账号，一个商家可以有多个店员 */
    private Long staffCount;

    // ===== coupon_template：券模板 =====
    /** 券模板数：含已下架的模板 */
    private Long couponTemplateCount;

    // ===== merchant_order：订单读模型 =====
    /** 已支付订单数：paid_at 非空（与看板 GMV 同口径） */
    private Long paidOrderCount;
    /** GMV：已支付订单的 pay_amount 合计 */
    private BigDecimal gmv;

    // ===== merchant_verification：核销读模型 =====
    /** 已核销订单数 */
    private Long verifiedOrderCount;

    // ===== merchant_settlement：待打款账单 =====
    /** 待打款应结金额：status = 0 的 net_amount 合计 */
    private BigDecimal pendingSettlementAmount;
    /** 待打款账单数：status = 0 */
    private Long pendingSettlementCount;
}
