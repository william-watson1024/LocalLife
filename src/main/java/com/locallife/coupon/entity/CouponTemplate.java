package com.locallife.coupon.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("coupon_template")
public class CouponTemplate {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 所属商家；NULL 表示平台券，全平台通用。 */
    private Long merchantId;
    @TableField(exist = false)
    private String merchantName;
    private String title;
    private BigDecimal thresholdAmount;
    private BigDecimal discountAmount;
    private Integer totalCount;
    private Integer issuedCount;
    private Integer perUserLimit;
    private Integer validDays;
    private Integer status;
    /** 1 普通券，2 秒杀券，3 定向券（只能由发券任务发放） */
    private Integer saleMode;
    /** 秒杀开始时间；普通券为空 */
    private LocalDateTime startAt;
    /** 秒杀结束时间；普通券为空 */
    private LocalDateTime endAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
