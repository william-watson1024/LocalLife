package com.locallife.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.locallife.common.security.AdminRoles;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端独立账号（{@code admin_user}），和 C 端 {@code user} 表没有外键/共用 id 的约定。
 * <p>
 * 密码只存 BCrypt hash，任何接口都不返回 {@code passwordHash}；角色变更/禁用由
 * {@code AdminAuthInterceptor} 每次请求回库校验，已签发的 admin token 立即受影响。
 */
@Data
@TableName("admin_user")
public class AdminUser {

    /** 超级管理员：全部管理端接口。 */
    public static final int ROLE_SUPER = AdminRoles.SUPER;
    /** 运营：用户、评价、商家、定向发券、平台券、平台活动与公告、售后工单。 */
    public static final int ROLE_OPERATOR = AdminRoles.OPERATOR;
    /** 财务：退款、对账、结算。 */
    public static final int ROLE_FINANCE = AdminRoles.FINANCE;

    /** 正常。 */
    public static final int STATUS_ENABLED = 0;
    /** 禁用：已签发的 token 在下一次请求即被拦截。 */
    public static final int STATUS_DISABLED = 1;

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 登录名，3-32 位，唯一。 */
    private String username;
    /** BCrypt hash，绝不返回给前端。 */
    private String passwordHash;
    /** 展示名，1-32 位。 */
    private String name;
    /** 1 超级管理员 / 2 运营 / 3 财务，见 ROLE_* 常量。 */
    private Integer role;
    /** 0 正常 / 1 禁用，见 STATUS_* 常量。 */
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
