package com.locallife.order.readmodel;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商家经营数据总览的聚合投影。
 * <p>
 * 不是实体、不对应表：只承接 {@link MerchantVerificationMapper#selectOverview} 的
 * COUNT/SUM 结果。金额字段在 SQL 里已经 COALESCE 成 0，这里仍用包装类型，
 * 兼容聚合函数在没有匹配行时的驱动行为。
 */
@Data
public class MerchantVerificationSummary {
    private Long todayCount;
    private BigDecimal todayAmount;
    private Long weekCount;
    private BigDecimal weekAmount;
    private Long totalCount;
    private BigDecimal totalAmount;
}
