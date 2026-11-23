package com.locallife.coupon.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("user_coupon")
public class UserCoupon {
    /** 领到手，还没被任何订单占用 */
    public static final int UNUSED = 0;
    /** 下单时锁住了，订单还没付钱 */
    public static final int LOCKED = 1;
    /** 订单支付成功，券已经抵扣掉 */
    public static final int USED = 2;
    /** 到期没用掉 */
    public static final int EXPIRED = 3;

    /** 分片表主键：雪花，64 张表各自自增会撞。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private Long templateId;
    private Long merchantId;
    private BigDecimal thresholdAmount;
    private BigDecimal discountAmount;
    private Integer status;
    private String orderNo;
    private LocalDateTime expireAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    private LocalDateTime usedAt;
}