package com.locallife.common.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

/**
 * 列表接口的分页参数，由 Spring 从 query string 绑定。
 * <p>
 * 非法值一律钳制、不报错：page 小于 1 按 1，size 小于 1 按 20，size 超过 100 按 100。
 * 前端和 Agent 工具都可能拼错参数，为这个回 400 只会把调用方逼去猜边界；钳制之后
 * 「越界就拿到一页正常数据」比「拿到一个错误」更好处理。
 * <p>
 * 取值的唯一入口是 {@link #pageNo()} / {@link #sizeNo()} / {@link #toPage()}：
 * getter 保留原始类型只是为了给 Spring 绑定，业务代码不要直接读字段。
 * <p>
 * size 上限和 {@code MybatisConfig} 里 {@code PaginationInnerInterceptor#setMaxLimit(100)}
 * 是同一个数：这里先挡一道，插件再兜一道，两边都不依赖对方。
 */
public class PageQuery {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    private Integer page = DEFAULT_PAGE;
    private Integer size = DEFAULT_SIZE;

    public Integer getPage() {
        return page;
    }

    public void setPage(Integer page) {
        this.page = (page == null || page < 1) ? DEFAULT_PAGE : page;
    }

    public Integer getSize() {
        return size;
    }

    public void setSize(Integer size) {
        this.size = (size == null || size < 1) ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
    }

    public int pageNo() {
        return page;
    }

    public int sizeNo() {
        return size;
    }

    public <T> Page<T> toPage() {
        return new Page<>(pageNo(), sizeNo());
    }
}
