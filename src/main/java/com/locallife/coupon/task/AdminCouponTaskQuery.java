package com.locallife.coupon.task;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/**
 * 运营后台失败任务列表的查询条件。
 * <p>
 * 由 Spring 从 query string 按组件名绑定；failed 沿用旧接口
 * {@code @RequestParam(defaultValue = "true")} 的语义：请求没带这个参数时按 true 处理，
 * 所以组件用包装类型，在紧凑构造器里把缺省值归一。
 */
public record AdminCouponTaskQuery(
        Boolean failed,
        Integer status,
        Long merchantId,
        String keyword,
        @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime from,
        @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime to) {

    public AdminCouponTaskQuery {
        failed = failed == null || failed;
    }
}
