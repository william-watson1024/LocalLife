package com.locallife.coupon.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 券详情缓存与接口的返回结构：券的基本展示字段 + 缓存状态（{@code AVAILABLE}/{@code MISSING}/{@code OFF_SHELF}）。
 * <p>
 * 归一化/空值语义由缓存层维护，查询服务只做“对外可见性”判断，两边共用同一份类型。
 */
public record CouponDetail(
        Long id,
        String state,
        String title,
        String merchantName,
        BigDecimal thresholdAmount,
        BigDecimal discountAmount,
        Integer perUserLimit,
        Integer validDays,
        LocalDateTime startAt,
        LocalDateTime endAt) {}
