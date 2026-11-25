package com.locallife.common.api;

import java.util.List;

/**
 * 游标分页结果：只支持上一页/下一页，不支持跳页。
 * <p>
 * {@code total} 只在首页返回，后续页为 {@code null}：深页不再重复 COUNT，
 * 前端用首页的 total 计算总页数即可。{@code nextCursor} 为空表示没有下一页。
 */
public record CursorPageResult<T>(
        List<T> records,
        Long total,
        int size,
        boolean hasMore,
        String nextCursor) {
}
