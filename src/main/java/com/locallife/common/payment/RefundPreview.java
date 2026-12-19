package com.locallife.common.payment;

import java.math.BigDecimal;

/** 当前能否新建退款申请。仅可退时提供预计金额，仅不可退时提供原因。 */
public record RefundPreview(String orderNo, boolean eligible, BigDecimal amount, String reason) {}
