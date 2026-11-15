package com.locallife.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 待退款单：钱已经到账，但订单不允许收货（已关闭 / 已经付过）。
 * <p>
 * 一笔支付流水只能生成一条退款单（{@code uk_payment}），
 * 所以渠道重复通知、消费者重复执行都不会退两次。
 */
@Data
@TableName("payment_refund")
public class PaymentRefund {

    public static final int WAIT = 0;
    public static final int DONE = 1;
    public static final int FAILED = 2;

    /** 订单已取消或已超时，钱才到账 */
    public static final String REASON_ORDER_CLOSED = "ORDER_CLOSED";
    /** 订单已经付过，又来了一笔新的流水 */
    public static final String REASON_DUPLICATE_PAY = "DUPLICATE_PAY";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long paymentId;
    private String channel;
    private BigDecimal amount;
    private String reason;
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
