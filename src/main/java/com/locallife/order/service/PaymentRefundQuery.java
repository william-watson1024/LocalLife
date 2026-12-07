package com.locallife.order.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;

/**
 * 订单侧只读的退款单查询端口。
 * <p>
 * 退款单归 payment 管，order 只读展示；实现由 payment 提供，order 不再 import
 * {@code payment.entity}/{@code payment.mapper}。
 */
public interface PaymentRefundQuery {

    int WAIT = 0;
    int DONE = 1;
    int FAILED = 2;
    int PROCESSING = 3;
    int MANUAL = 4;
    int MANUAL_DONE = 5;

    /** 该订单最新一条用户主动退款；没有返回 null。 */
    RefundSnapshot latestUserRefund(String orderNo);

    /** 批量取每个订单最新一条用户主动退款，key 是 orderNo。 */
    Map<String, RefundSnapshot> latestUserRefunds(Collection<String> orderNos);

    /** 退款单快照：只暴露订单侧展示需要的字段。 */
    record RefundSnapshot(
            Long id,
            String orderNo,
            Integer status,
            String reason,
            BigDecimal amount,
            LocalDateTime createdAt,
            LocalDateTime refundedAt,
            String lastError) {}
}
