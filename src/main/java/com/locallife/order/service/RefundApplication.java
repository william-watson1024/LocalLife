package com.locallife.order.service;

/**
 * 用户退款申请端口：退款编排仍在 payment，order 只负责暴露下单方的入口。
 */
public interface RefundApplication {

    PaymentRefundQuery.RefundSnapshot apply(Long userId, String orderNo, String reasonCode, String reasonText);
}
