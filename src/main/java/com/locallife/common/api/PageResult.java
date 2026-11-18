package com.locallife.common.api;

import com.baomidou.mybatisplus.core.metadata.IPage;

import java.util.List;

/**
 * 列表接口的统一分页结果。
 * <p>
 * 不直接把 MyBatis-Plus 的 {@code IPage} 丢给前端：那个对象的字段跟着插件版本变，
 * 还有 {@code orders}/{@code optimizeCountSql} 这类内部开关。这里只留前端和 Agent 读工具需要的五样东西。
 * <p>
 * {@code hasMore} 是冗余字段（{@code page * size < total}），但列表页最常问的就是「还要不要继续拉」，
 * 让每个调用方各算一遍反而容易算错边界——比如 page 超出末页时 total 仍大于 0，但已经没有下一页了。
 */
public record PageResult<T>(
        List<T> records,
        long total,
        int page,
        int size,
        boolean hasMore) {

    public static <T> PageResult<T> of(IPage<T> page) {
        long total = page.getTotal();
        long size = page.getSize();
        long current = page.getCurrent();
        return new PageResult<>(
                page.getRecords(),
                total,
                (int) current,
                (int) size,
                // page 超出末页时 current * size 已经大于 total，这里自然为 false
                size > 0 && current * size < total);
    }
}
