package com.locallife.payment.gateway;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 渠道账单里的一行。
 * <p>
 * 真实渠道给的是 CSV，这里只保留对账需要的四样东西；解析成这个结构之后，
 * 比对逻辑就和具体渠道无关了。
 */
public record BillRow(
        String orderNo,          // 商户单号（我们的 orderNo）
        String channelTradeNo,   // 渠道流水号
        BigDecimal amount,       // 金额，单位「元」
        String status,           // SUCCESS / REFUND / CLOSED / REVOKED
        LocalDateTime tradeTime
) {
}
