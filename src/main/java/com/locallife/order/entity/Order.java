package com.locallife.order.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@TableName("orders")
public class Order {
    public static final int WAIT_PAY = com.locallife.common.payment.OrderStatuses.WAIT_PAY;
    public static final int PAID = com.locallife.common.payment.OrderStatuses.PAID;
    public static final int CANCELLED = com.locallife.common.payment.OrderStatuses.CANCELLED;
    public static final int TIMEOUT_CLOSED = com.locallife.common.payment.OrderStatuses.TIMEOUT_CLOSED;
    public static final int ABNORMAL = com.locallife.common.payment.OrderStatuses.ABNORMAL;
    /** 已核销：券码在商户处用掉，订单流程的终态 */
    public static final int VERIFIED = com.locallife.common.payment.OrderStatuses.VERIFIED;
    /** 退款中：用户已申请，退款任务还在执行/重试 */
    public static final int REFUNDING = com.locallife.common.payment.OrderStatuses.REFUNDING;
    /** 已退款：渠道退款成功，库存与券已回补 */
    public static final int REFUNDED = com.locallife.common.payment.OrderStatuses.REFUNDED;

    /** 分片表主键：雪花，64 张表各自自增会撞。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long merchantId;
    private Long productId;
    private String productTitle;
    private Integer quantity;
    /**
     * 多菜品明细（JSON 数组）。旧订单为 NULL，读取时回退到 product_id/product_title/quantity。
     * 不直接把原始串返给前端：{@link #items} 才是解析后的明细。
     */
    @JsonIgnore
    private String itemsJson;
    /** 解析后的明细，不落库；detail/myOrders/create 返回前由 Service 回填。 */
    @TableField(exist = false)
    private List<OrderItem> items;
    private BigDecimal originalAmount;
    private BigDecimal discountAmount;
    private BigDecimal payAmount;
    private Long userCouponId;
    /** 下单幂等键：与 user_id 组成唯一索引；不返回给前端，仅供内部找回订单。 */
    @JsonIgnore
    private String requestId;
    private String voucherCode;
    private Integer status;
    private LocalDateTime payDeadline;
    private LocalDateTime paidAt;
    private LocalDateTime verifiedAt;
    private LocalDateTime closedAt;
    /** 订单视图字段：最新一笔用户退款的状态，不落库 */
    @TableField(exist = false)
    private Integer refundStatus;
    @TableField(exist = false)
    private String refundReason;
    @TableField(exist = false)
    private LocalDateTime refundedAt;
    @TableField(exist = false)
    private String refundLastError;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}