package com.locallife.payment.gateway;

import java.time.LocalDateTime;

/** 发起支付的结果：前端拿着 payUrl 去跳转 */
public record PrepayResult(String channel, String payUrl, LocalDateTime expiresAt) {
}
