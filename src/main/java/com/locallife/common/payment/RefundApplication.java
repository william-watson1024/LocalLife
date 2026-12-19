package com.locallife.common.payment;

/**
 * 用户退款申请端口：退款编排仍在 payment，order 只负责暴露下单方的入口。
 */
public interface RefundApplication {

    RefundPreview preview(Long userId, String orderNo);

    RefundSnapshot apply(Long userId, String orderNo, String reasonCode, String reasonText);
}
