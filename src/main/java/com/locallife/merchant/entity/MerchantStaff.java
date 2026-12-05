package com.locallife.merchant.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 商户员工账号。
 * <p>
 * 和 C 端 {@code user} 完全分开：商户不领券、不下单，C 端用户也不能登录商户后台。
 * 一个商户可以有多个店员，核销记录里分别留痕（staff_id）。
 */
@Data
@TableName("merchant_staff")
public class MerchantStaff {

    public static final int ENABLED = 0;
    public static final int DISABLED = 1;

    public static final int ROLE_OWNER = 1;
    public static final int ROLE_STAFF = 2;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long merchantId;
    private String phone;
    private String name;
    /** 1 店长 2 店员 */
    private Integer role;
    private String passwordHash;
    /** 0 正常 1 禁用 */
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
