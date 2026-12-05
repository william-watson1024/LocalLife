package com.locallife.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端操作审计日志：只记录管理端**写操作**（POST/PUT/PATCH/DELETE）。
 * <p>
 * 记录的是「谁、什么时候、用什么方法、访问了哪个路径、结果如何」，**不记录请求体**
 * （请求体里可能有密码、手机号等隐私）；{@code query} 只保留 query string 并截断 1000 字符。
 * 业务失败（业务码非 0、AdminGuard/权限 403、参数校验失败）也记 {@code success=0}。
 * <p>
 * 写入方是 {@code AdminAuditInterceptor}：preHandle 取管理员身份，afterCompletion 落库，
 * 写失败只打日志，不影响业务请求。审计日志本身只有 GET 查询接口，不会自己记录自己。
 */
@Data
@TableName("admin_operation_log")
public class AdminOperationLog {

    /** 成功：请求没有抛异常、HTTP 状态 < 400，且业务码为 0/不存在 */
    public static final int SUCCESS = 1;
    /** 失败：请求抛异常、HTTP 状态 >= 400，或业务码非 0（AdminGuard/权限 403、参数校验、BIZ_ERROR 等） */
    public static final int FAILURE = 0;

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 操作人 admin_user.id（管理端独立账号；不再对应 user 表） */
    private Long adminId;
    /** 操作人展示名快照：admin_user.name（为空时回落到 username） */
    private String adminName;
    private String method;
    /** 请求路径（不含 query string） */
    private String path;
    /** query string，截断 1000；不记录请求体 */
    private String query;
    private Integer statusCode;
    /** 1 成功 / 0 失败，见 {@link #SUCCESS} / {@link #FAILURE} */
    private Integer success;
    private String errorMessage;
    private String ip;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
