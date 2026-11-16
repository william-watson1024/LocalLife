package com.locallife.order.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("orders")
public class Order {
    public static final int WAIT_PAY = 10;
    public static final int PAID = 20;
    public static final int CANCELLED = 30;
    public static final int TIMEOUT_CLOSED = 40;
    public static final int ABNORMAL = 50;
    /** 已核销：券码在商户处用掉，订单流程的终态 */
    public static final int VERIFIED = 60;

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long merchantId;
    private Long productId;
    private String productTitle;
    private Integer quantity;
    private BigDecimal originalAmount;
    private BigDecimal discountAmount;
    private BigDecimal payAmount;
    private Long userCouponId;
    private String voucherCode;
    private Integer status;
    private LocalDateTime payDeadline;
    private LocalDateTime paidAt;
    private LocalDateTime verifiedAt;
    private LocalDateTime closedAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}