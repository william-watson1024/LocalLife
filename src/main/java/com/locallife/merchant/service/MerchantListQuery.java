package com.locallife.merchant.service;

import java.math.BigDecimal;

/**
 * C 端商家列表的筛选条件。
 * <p>
 * 由 Controller 按 query record 的方式直接绑定查询参数，组件名就是参数名：
 * {@code category}、{@code keyword}、{@code maxAvgPrice}、{@code minRating}、
 * {@code hasPrivateRoom}、{@code maxMetroDistanceM}。全部可选，缺省为 {@code null}。
 * <p>
 * 每个字段都是「有值才过滤」：{@code null} 表示该维度不过滤，调用方不能先归一成默认值，
 * 否则会改变已有的筛选语义（例如把 null 的包间条件当成「不要包间」）。
 */
public record MerchantListQuery(
        String category,
        String keyword,
        BigDecimal maxAvgPrice,
        BigDecimal minRating,
        Boolean hasPrivateRoom,
        Integer maxMetroDistanceM) {}
