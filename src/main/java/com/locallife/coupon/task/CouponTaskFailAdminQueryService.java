package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 运营后台的失败明细查询：分页、游标分页与导出取数。
 * <p>
 * 任务是否存在由 {@link CouponTaskAdminQueryService#requireTask} 统一校验；
 * 展示字段由 {@link CouponTaskAdminViews} 统一组装，这里只负责筛选、分页与导出口径。
 */
@Service
@RequiredArgsConstructor
public class CouponTaskFailAdminQueryService {

    private final CouponTaskFailMapper failMapper;
    private final CouponTaskAdminQueryService taskQuery;
    private final CouponTaskAdminViews views;

    public PageResult<CouponTaskAdminViews.AdminCouponTaskFailView> failures(
            Long taskId, Integer status, PageQuery query) {
        taskQuery.requireTask(taskId);
        Integer target = CouponTaskFailPages.requireStatus(status);
        Page<CouponTaskFail> raw = failMapper.selectPage(query.toPage(),
                failWrapper(taskId, target)
                        .orderByAsc(CouponTaskFail::getRowNo)
                        .orderByAsc(CouponTaskFail::getId));
        Page<CouponTaskAdminViews.AdminCouponTaskFailView> out =
                new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        out.setRecords(raw.getRecords().stream().map(views::failView).toList());
        return PageResult.of(out);
    }

    /**
     * 游标分页：按 (row_no,id) 做 keyset，首页 COUNT，后续页不再 COUNT。
     * total 为 null 表示不是首页；前端保留首页的 total 计算总页数。
     */
    public CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView> failuresCursor(
            Long taskId, Integer status, String cursor, PageQuery query) {
        taskQuery.requireTask(taskId);
        Integer target = CouponTaskFailPages.requireStatus(status);
        return CouponTaskFailPages.cursor(failMapper, failWrapper(taskId, target), cursor, query,
                views::failView);
    }

    /** 导出前取齐并校验上限；调用方负责写响应。 */
    public List<CouponTaskFail> allFailures(Long taskId, Integer status) {
        taskQuery.requireTask(taskId);
        Integer target = CouponTaskFailPages.requireStatus(status);
        List<CouponTaskFail> rows = failMapper.selectList(new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(target != null, CouponTaskFail::getStatus, target)
                .isNotNull(Objects.equals(target, CouponTaskFail.OPEN), CouponTaskFail::getUserId)
                .orderByAsc(CouponTaskFail::getRowNo)
                .orderByAsc(CouponTaskFail::getId)
                .last("LIMIT " + (CouponTaskAdminFilters.MAX_EXPORT + 1)));
        if (rows.size() > CouponTaskAdminFilters.MAX_EXPORT) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "导出失败名单超过 " + CouponTaskAdminFilters.MAX_EXPORT + " 条，请缩小范围");
        }
        return rows;
    }

    private LambdaQueryWrapper<CouponTaskFail> failWrapper(Long taskId, Integer status) {
        return new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(status != null, CouponTaskFail::getStatus, status)
                // 待处理 tab 只看用户级失败；格式错误行（user_id 为空）在「全部」里看
                .isNotNull(status != null && status == CouponTaskFail.OPEN, CouponTaskFail::getUserId);
    }
}
