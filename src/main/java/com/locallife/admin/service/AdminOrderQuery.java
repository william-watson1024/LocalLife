package com.locallife.admin.service;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/**
 * 平台订单列表查询条件，由 Spring 从 query string 构造绑定。
 * <p>
 * merchantId / status / refundStatus 精确匹配，keyword 模糊匹配 orderNo 或 productTitle；
 * from/to 是按 {@code paidAt} 的日期闭区间（yyyy-MM-dd，to 含当天）。所有字段都可为空。
 */
public record AdminOrderQuery(
        Long merchantId,
        Integer status,
        Integer refundStatus,
        String keyword,
        @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate from,
        @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate to) {}
