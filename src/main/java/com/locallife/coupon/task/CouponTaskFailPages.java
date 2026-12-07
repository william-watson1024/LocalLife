package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;

import java.util.List;
import java.util.function.Function;

/**
 * 失败明细的流式分页：按 {@code (row_no,id)} 做 keyset，首页 COUNT，后续页不再 COUNT。
 * <p>
 * 运营后台（全量口径）和商户端（只看自己任务）的筛选条件不同，
 * 但游标推进规则、页大小、{@code hasMore} 判定必须一致，否则两端翻页行为会分叉。
 */
final class CouponTaskFailPages {

    private CouponTaskFailPages() {}

    /** 校验并归一化失败状态筛选：null=全部，{@code OPEN}/{@code RESOLVED} 精确匹配。 */
    static Integer requireStatus(Integer status) {
        if (status != null && status != CouponTaskFail.OPEN && status != CouponTaskFail.RESOLVED) {
            throw new BizException(ResultCode.PARAM_ERROR, "失败状态不正确");
        }
        return status;
    }

    /**
     * 查一页失败明细。
     *
     * @param filter    调用方已带业务筛选（任务 id、状态等）的查询条件，方法内部会追加 keyset 与排序
     * @param rowMapper 把行转成各端自己的视图；商户端直接用 {@code Function.identity()}
     */
    static <R> CursorPageResult<R> cursor(CouponTaskFailMapper failMapper,
                                          LambdaQueryWrapper<CouponTaskFail> filter,
                                          String cursor, PageQuery query,
                                          Function<CouponTaskFail, R> rowMapper) {
        CouponTaskFailCursor after = CouponTaskFailCursor.decode(cursor);
        int size = query.sizeNo();

        Long total = after == null ? failMapper.selectCount(filter) : null;

        if (after != null) {
            filter.and(w -> w.gt(CouponTaskFail::getRowNo, after.rowNo())
                    .or(o -> o.eq(CouponTaskFail::getRowNo, after.rowNo())
                            .gt(CouponTaskFail::getId, after.id())));
        }
        filter.orderByAsc(CouponTaskFail::getRowNo)
                .orderByAsc(CouponTaskFail::getId)
                .last("LIMIT " + (size + 1));

        List<CouponTaskFail> rows = failMapper.selectList(filter);
        boolean hasMore = rows.size() > size;
        if (hasMore) {
            rows = rows.subList(0, size);
        }
        String next = null;
        if (hasMore && !rows.isEmpty()) {
            CouponTaskFail last = rows.get(rows.size() - 1);
            next = new CouponTaskFailCursor(last.getRowNo(), last.getId()).encode();
        }
        return new CursorPageResult<>(rows.stream().map(rowMapper).toList(),
                total, size, hasMore, next);
    }
}
