package com.locallife.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单：系统原因（关单到账 / 重复支付）或用户主动申请。
 * <p>
 * 一笔支付流水只能生成一条退款单（{@code uk_payment}），
 * 所以渠道重复通知、消费者重复执行都不会退两次。
 * <p>
 * 状态流转：0 待退款 →（任务抢占）3 退款中 → 1 已退款 / 2 退款失败（可重试，超过次数等人工）。
 * 4 需人工 的单退出自动流程，由运营线下核对并确认已退款后标记成 5 已退款（人工终态）。
 * <p>
 * 5 表示「运营已确认线下退款完成」：和 1 一样是终态，写 {@code refunded_at}。
 * 用户退款会同时把订单推进到 80 已退款并回补库存/券；系统退款（关单到账/重复支付）
 * 没有订单状态变更，只终结退款单，物流在关单时已经处理过。
 */
@Data
@TableName("payment_refund")
public class PaymentRefund {

    public static final int WAIT = 0;
    public static final int DONE = 1;
    public static final int FAILED = 2;
    /** 已发起、结果未知：只能查询，不能再次发起 */
    public static final int PROCESSING = 3;
    /** 查了很多次渠道仍未给出结论，退出自动流程，等人工核对 */
    public static final int MANUAL = 4;
    /** 运营已确认线下退款：人工终态；用户退款订单已到 80、库存/券已回补，系统退款只终结单据 */
    public static final int MANUAL_DONE = 5;

    /** 订单已取消或已超时，钱才到账 */
    public static final String REASON_ORDER_CLOSED = "ORDER_CLOSED";
    /** 订单已经付过，又来了一笔新的流水 */
    public static final String REASON_DUPLICATE_PAY = "DUPLICATE_PAY";
    /** 用户主动申请退款（未核销） */
    public static final String REASON_USER_CANCEL = "USER_CANCEL";

    /** 分片表主键：雪花，64 张表各自自增会撞。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String orderNo;
    private Long paymentId;
    private String channel;
    private BigDecimal amount;
    private String reason;
    private Integer status;
    private Integer retryCount;
    private String lastError;
    private LocalDateTime refundedAt;
    /** 已向渠道查询结果的次数，退避用它算 */
    private Integer queryCount;
    /** 本地结算连续失败次数；结算成功后清零，达到上限转人工 */
    private Integer settleFailCount;
    /** 下次允许查询的时间；为空表示随时可查 */
    private LocalDateTime nextCheckAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
