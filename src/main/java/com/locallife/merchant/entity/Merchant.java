package com.locallife.merchant.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("merchant")
public class Merchant {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String category;
    private String address;
    private String phone;
    private String businessHours;
    private BigDecimal latitude;
    private BigDecimal longitude;
    private String tags;
    private BigDecimal avgPrice;
    private BigDecimal rating;
    private Integer hasPrivateRoom;
    private Integer metroDistanceM;
    private Integer spicyLevel;
    /** 平台账号状态：0 停用 / 1 正常。管理端停用、商户登录、MerchantGuard 只看它。 */
    private Integer status;
    /** 开业状态：0 待开业 / 1 营业中 / 2 停业。C 端展示只看营业中。 */
    private Integer openStatus;
    /**
     * 单店佣金率（0-1，4 位小数）。非空时覆盖全局配置 {@code settlement.commission-rate}；
     * NULL 表示该店沿用全局费率。只影响之后生成的结算账单。
     */
    private BigDecimal commissionRate;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}