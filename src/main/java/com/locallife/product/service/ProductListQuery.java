package com.locallife.product.service;

import java.math.BigDecimal;

/**
 * C 端套餐列表的筛选条件。
 * <p>
 * 由 Controller 按 query record 的方式直接绑定查询参数，组件名就是参数名：
 * {@code merchantId}、{@code keyword}、{@code maxPrice}、{@code inStockOnly}、{@code sort}。
 * 全部可选，缺省为 {@code null}，{@code null} 表示该维度不过滤。
 * <p>
 * {@code maxPrice} 是套餐单价上限，{@code inStockOnly=true} 只保留 {@code stock > 0}；
 * 两者都和排序、分页一起下推到 SQL，在分页之前生效。
 * {@code sort} 只认 {@code price-asc}（默认）/ {@code price-desc} / {@code stock}，
 * 其它值一律按默认排序处理。
 */
public record ProductListQuery(
        Long merchantId,
        String keyword,
        BigDecimal maxPrice,
        Boolean inStockOnly,
        String sort) {}
