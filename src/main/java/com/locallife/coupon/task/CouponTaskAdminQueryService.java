package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 运营后台的发券失败任务查询：失败任务列表与任务详情。
 * <p>
 * 只读，不改任务状态；失败任务的口径是 coupon_task.status IN (2,4,5)，
 * 失败明细查询在 {@link CouponTaskFailAdminQueryService}，展示字段组装在
 * {@link CouponTaskAdminViews}，统计在 {@link CouponTaskAdminStatsService}。
 */
@Service
@RequiredArgsConstructor
public class CouponTaskAdminQueryService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskAdminViews views;

    public PageResult<CouponTaskAdminViews.AdminCouponTaskView> list(
            AdminCouponTaskQuery filter, PageQuery query) {
        String kw = CouponTaskAdminFilters.normalizeKeyword(filter.keyword());
        CouponTaskAdminFilters.validateRange(filter.from(), filter.to());
        CouponTaskAdminFilters.validateTaskStatus(filter.status());

        LambdaQueryWrapper<CouponTask> wrapper = new LambdaQueryWrapper<CouponTask>()
                .in(filter.failed(), CouponTask::getStatus, CouponTaskAdminFilters.FAILED_STATUSES)
                .eq(filter.status() != null, CouponTask::getStatus, filter.status())
                .eq(filter.merchantId() != null, CouponTask::getMerchantId, filter.merchantId())
                .ge(filter.from() != null, CouponTask::getFinishedAt, filter.from())
                .le(filter.to() != null, CouponTask::getFinishedAt, filter.to())
                .orderByDesc(CouponTask::getUpdatedAt)
                .orderByDesc(CouponTask::getId);
        if (kw != null) {
            wrapper.and(w -> w.like(CouponTask::getTaskNo, kw).or().like(CouponTask::getTitle, kw));
        }

        Page<CouponTask> raw = taskMapper.selectPage(query.toPage(), wrapper);
        return views.viewPage(raw);
    }

    public CouponTaskAdminViews.AdminCouponTaskDetail detail(Long taskId) {
        return views.detail(requireTask(taskId));
    }

    /** 后台多个入口共用的存在性校验；不存在按 404 处理。 */
    public CouponTask requireTask(Long taskId) {
        CouponTask task = taskId == null ? null : taskMapper.selectById(taskId);
        if (task == null) {
            throw new BizException(ResultCode.NOT_FOUND, "发券任务不存在");
        }
        return task;
    }
}
