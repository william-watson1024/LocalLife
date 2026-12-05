package com.locallife.order.readmodel;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 核销读模型的按商家汇总投影，结算生成账单时使用。
 * <p>
 * 不是实体、不对应表：只承接 {@link MerchantVerificationMapper#selectDailyAggregate}
 * 的 GROUP BY 结果。{@link MerchantVerificationMapper#selectTotalsSince} 只查单个商家，
 * 不返回 merchant_id，此时 {@code merchantId} 为 null。
 */
@Data
public class MerchantVerificationDaily {
    private Long merchantId;
    private Long orderCount;
    private BigDecimal grossAmount;
}
