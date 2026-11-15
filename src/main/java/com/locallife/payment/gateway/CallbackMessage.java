package com.locallife.payment.gateway;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 验签通过后的回调内容：只保留我们真正要用的四个字段 */
public record CallbackMessage(String orderNo, String channelTradeNo, BigDecimal amount, LocalDateTime paidAt) {
}
