package com.locallife.admin.service;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/**
 * 管理端操作日志查询条件，由 Spring 从 query string 构造绑定。
 * <p>
 * adminId / success 精确匹配，path 模糊匹配；from/to 是 {@code created_at} 的日期闭区间
 * （yyyy-MM-dd，to 含当天）。所有字段都可为空，为空表示不按该条件过滤。
 */
public record AuditLogQuery(
        Long adminId,
        String path,
        Integer success,
        @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate from,
        @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate to) {}
