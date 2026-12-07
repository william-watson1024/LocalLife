package com.locallife.common.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;

import java.util.function.Function;

/**
 * 后台列表 / 详情的两条通用查询路径。
 * <p>
 * 单表分页：筛选与排序由调用方拼进 {@link LambdaQueryWrapper}，这里只负责
 * {@link PageQuery} → {@link PageResult} 的转换；需要裁剪响应字段时再传一个行映射函数。
 * 按主键取行：不存在统一 404，避免每个服务各写一遍 null 判断。
 */
public final class AdminQueries {

    private AdminQueries() {}

    /** 单表分页，记录直接返回实体。 */
    public static <T> PageResult<T> page(BaseMapper<T> mapper, PageQuery query,
                                         LambdaQueryWrapper<T> filter) {
        return PageResult.of(mapper.selectPage(query.toPage(), filter));
    }

    /** 单表分页 + 行映射，用于管理端只暴露部分字段的响应。 */
    public static <T, R> PageResult<R> page(BaseMapper<T> mapper, PageQuery query,
                                            LambdaQueryWrapper<T> filter,
                                            Function<T, R> rowMapper) {
        IPage<T> source = mapper.selectPage(query.toPage(), filter);
        Page<R> out = new Page<>(source.getCurrent(), source.getSize(), source.getTotal());
        out.setRecords(source.getRecords().stream().map(rowMapper).toList());
        return PageResult.of(out);
    }

    /** 按主键取一行；id 为空或行不存在都按 404 处理。 */
    public static <T> T requireById(BaseMapper<T> mapper, Long id, String notFoundMessage) {
        T entity = id == null ? null : mapper.selectById(id);
        if (entity == null) {
            throw new BizException(ResultCode.NOT_FOUND, notFoundMessage);
        }
        return entity;
    }
}
