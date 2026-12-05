package com.locallife.settlement.entity;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商家结算汇总的聚合投影。
 * <p>
 * 不是实体、不对应表：只承接 {@code MerchantSettlementMapper#selectMerchantSummary} 的
 * COUNT/SUM 结果。金额在 SQL 里已经 COALESCE 成 0，这里仍用包装类型，兼容没有匹配行时
 * 聚合函数的驱动行为。
 */
@Data
public class MerchantSettlementSummary {
    private BigDecimal pendingAmount;
    private Long pendingCount;
    private BigDecimal paidAmount;
    private Long paidCount;
}
