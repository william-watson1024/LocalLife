package com.locallife.common.payment;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发起支付所需的订单快照：payment 只认这几个字段，不依赖 order 实体。
 */
public record PaymentOrder(
        String orderNo,
        Long userId,
        BigDecimal payAmount,
        LocalDateTime payDeadline) {}
