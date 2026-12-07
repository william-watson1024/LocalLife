package com.locallife.common.payment;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单快照：payment 内部发事件、order 退款展示/读模型共用，不暴露 payment 实体。
 */
public record RefundSnapshot(
        Long id,
        String orderNo,
        Integer status,
        String reason,
        BigDecimal amount,
        LocalDateTime createdAt,
        LocalDateTime refundedAt,
        String lastError) {}
