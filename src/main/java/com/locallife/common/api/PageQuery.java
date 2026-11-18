package com.locallife.common.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

/**
 * 列表接口的分页参数，由 Spring 从 query string 绑定。
 * <p>
 * 非法值一律钳制、不报错：page 小于 1 按 1，size 小于 1 按 20，size 超过 100 按 100，
 * 连 {@code page=abc} 这种不是数字的也退回默认值。
 * 为什么用 String 接参、自己解析：如果把字段声明成 Integer，Spring 在绑定时就会抛
 * 绑定异常（400），根本没机会钳制；契约要求「非法值不报错」，解析就得自己做。
 * <p>
 * 取值的唯一入口是 {@link #pageNo()} / {@link #sizeNo()} / {@link #toPage()}。
 * getter 只是给 Spring 绑定用的原始字符串，业务代码不要读。
 * <p>
 * size 上限和 {@code MybatisConfig} 里 {@code PaginationInnerInterceptor#setMaxLimit(100)}
 * 是同一个数：这里先挡一道，插件再兜一道，两边都不依赖对方。
 */
public class PageQuery {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    private String page;
    private String size;

    public String getPage() {
        return page;
    }

    public void setPage(String page) {
        this.page = page;
    }

    public String getSize() {
        return size;
    }

    public void setSize(String size) {
        this.size = size;
    }

    public int pageNo() {
        Integer value = parseInt(page);
        return (value == null || value < DEFAULT_PAGE) ? DEFAULT_PAGE : value;
    }

    public int sizeNo() {
        Integer value = parseInt(size);
        if (value == null || value < 1) return DEFAULT_SIZE;
        return Math.min(value, MAX_SIZE);
    }

    public <T> Page<T> toPage() {
        return new Page<>(pageNo(), sizeNo());
    }

    private static Integer parseInt(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            // "abc"、"1.5"、超长数字都走这里：看不懂就别猜，退回默认
            return null;
        }
    }
}
