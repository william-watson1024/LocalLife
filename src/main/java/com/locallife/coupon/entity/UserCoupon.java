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
    /** 适用商家；NULL 表示平台券，全平台通用，领取后展示的 merchantName 为空。 */
    private Long merchantId;
    /** 券名，来自模板；只用于展示，不落库 */
    @TableField(exist = false)
    private String title;
    /** 适用商家名，来自商家表；只用于展示，空表示平台通用 */
    @TableField(exist = false)
    private String merchantName;
    private BigDecimal thresholdAmount;
    private BigDecimal discountAmount;
    private Integer status;
    private String orderNo;
    /** 实际执行发券的任务；普通领取/秒杀为空 */
    private Long taskId;
    /** 幂等根任务；重试/续传共享，同一 root + user 只发一张 */
    private Long rootTaskId;
    /** 批次号；V2 批量发券使用 */
    private Integer batchNo;
    private LocalDateTime expireAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    private LocalDateTime usedAt;
}