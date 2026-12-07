package com.locallife.common.support;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageResult;

import java.util.function.Function;

/**
 * 分页结果映射：把 MyBatis-Plus 的 {@code IPage<实体>} 在保留 total / current / size 的前提下
 * 映射成对外的 {@link PageResult}。
 * <p>
 * 每个列表接口都要走「new Page 承接分页信息 → setRecords 映射当页行 → PageResult.of」三步，
 * 逐个手写容易漏掉 total 或顺序写错；这里只做这一件事，hasMore 仍由 {@link PageResult#of}
 * 统一计算，不另造一套分页语义。
 */
public final class PageResults {

    private PageResults() {}

    /** 保留分页信息，把当页实体按 {@code toRow} 映射成对外行对象。 */
    public static <E, R> PageResult<R> map(IPage<E> result, Function<E, R> toRow) {
        Page<R> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(toRow).toList());
        return PageResult.of(out);
    }
}
