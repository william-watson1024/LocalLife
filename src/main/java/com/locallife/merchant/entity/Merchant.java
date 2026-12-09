package com.locallife.merchant.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("merchant")
public class Merchant {

    /** 入驻审核：待审核（注册写入的初始值）。 */
    public static final int AUDIT_PENDING = 0;
    /** 入驻审核：已通过（历史存量商家与审核通过的商家）。 */
    public static final int AUDIT_APPROVED = 1;
    /** 入驻审核：已驳回，备注里是给商家的原因。 */
    public static final int AUDIT_REJECTED = 2;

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
     * 入驻审核状态：0 待审核 / 1 已通过 / 2 已驳回。注册写 0，管理端审核写 1/2。
     * 与 {@code status}（平台账号状态）独立：审核管「能不能进」，status 管「进过之后有没有被平台停用」。
     */
    private Integer auditStatus;
    /** 审核备注：驳回时给商家的原因；通过时一般为空。 */
    private String auditRemark;
    /** 最近一次审核时间，由管理端写入。 */
    private LocalDateTime auditAt;
    /**
     * 单店佣金率（0-1，4 位小数）。非空时覆盖全局配置 {@code settlement.commission-rate}；
     * NULL 表示该店沿用全局费率。只影响之后生成的结算账单。
     * 不返回给 C 端：管理端详情走 DTO；实体直接序列化在 /api/merchants。
     */
    @JsonIgnore
    private BigDecimal commissionRate;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}