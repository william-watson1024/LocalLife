package com.locallife.common.payment;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单只读快照：payment 做金额校验、状态判断和退款分支时使用。
 */
public record OrderSnapshot(
        Long id,
        Long userId,
        Long merchantId,
        String orderNo,
        Integer status,
        BigDecimal payAmount,
        Long userCouponId,
        LocalDateTime payDeadline,
        LocalDateTime paidAt) {}
