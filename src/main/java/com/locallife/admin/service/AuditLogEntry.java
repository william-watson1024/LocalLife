package com.locallife.admin.service;

/**
 * 一条待写入的审计日志：由 {@code AdminAuditInterceptor} 在请求完成后组装。
 * <p>
 * 字段与 {@code admin_operation_log} 的列一一对应；写入时由
 * {@link AdminAuditLogService#record} 负责按列宽截断，这里只做参数传递。
 * {@code adminId} 为空表示请求没有管理员身份（未登录/登录接口），不写日志。
 */
public record AuditLogEntry(
        Long adminId,
        String adminName,
        String method,
        String path,
        String query,
        Integer statusCode,
        boolean success,
        String errorMessage,
        String ip) {}
