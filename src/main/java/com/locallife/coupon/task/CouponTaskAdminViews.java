package com.locallife.coupon.task;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 运营后台发券视图的组装：任务行/详情/失败明细的返回结构，以及对外的字段口径。
 * <p>
 * 查询与统计分别由 {@link CouponTaskAdminQueryService} / {@link CouponTaskAdminStatsService} /
 * {@link CouponTaskDisplayNames} 提供，这里只负责把数据拼成前端契约，不再做 SQL。
 */
@Component
@RequiredArgsConstructor
public class CouponTaskAdminViews {

    private final CouponTaskAdminStatsService stats;
    private final CouponTaskDisplayNames names;

    public record AdminCouponTaskView(
            CouponTask task,
            String taskId,
            String merchantName,
            String templateTitle,
            long openFailCount) {}

    public record AdminCouponTaskDetail(
            CouponTask task,
            String taskId,
            String parentTaskNo,
            String rootTaskNo,
            String merchantName,
            String templateTitle,
            long openFailCount,
            long resolvedFailCount) {}

    public record AdminCouponTaskFailView(
            Integer rowNo,
            String userId,
            String inputValue,
            String reasonCode,
            String reason,
            Integer attemptCount,
            Integer status,
            String resolvedByTaskNo,
            LocalDateTime createdAt) {}

    /** 任务列表整页回填展示字段；每页固定多三次批量查询，不随行数增长。 */
    PageResult<AdminCouponTaskView> viewPage(Page<CouponTask> raw) {
        Map<Long, String> merchantNames = names.merchantNames(raw.getRecords());
        Map<Long, String> templateTitles = names.templateTitles(raw.getRecords());
        Map<Long, Long> openCounts = stats.openFailCounts(raw.getRecords());

        Page<AdminCouponTaskView> out = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        out.setRecords(raw.getRecords().stream()
                .map(task -> new AdminCouponTaskView(
                        task,
                        String.valueOf(task.getId()),
                        merchantNames.getOrDefault(task.getMerchantId(), "商家 #" + task.getMerchantId()),
                        templateTitles.getOrDefault(task.getTemplateId(), "券 #" + task.getTemplateId()),
                        openCounts.getOrDefault(task.getId(), 0L)))
                .toList());
        return PageResult.of(out);
    }

    /** 任务详情：单任务展示字段 + 未处理/已解决失败数。 */
    AdminCouponTaskDetail detail(CouponTask task) {
        return new AdminCouponTaskDetail(task, String.valueOf(task.getId()),
                task.getParentTaskId() == null ? null : "CT" + task.getParentTaskId(),
                task.getRootTaskId() == null ? null : "CT" + task.getRootTaskId(),
                names.merchantName(task.getMerchantId()),
                names.templateTitle(task.getTemplateId()),
                stats.countOpenFail(task.getId()), stats.countResolvedFail(task.getId()));
    }

    /** 失败明细行：用户 id 与关联子任务号都转成字符串，前端不处理大整数。 */
    public AdminCouponTaskFailView failView(CouponTaskFail fail) {
        return new AdminCouponTaskFailView(
                fail.getRowNo(),
                fail.getUserId() == null ? null : String.valueOf(fail.getUserId()),
                fail.getInputValue(),
                fail.getReasonCode(),
                fail.getReason(),
                fail.getAttemptCount(),
                fail.getStatus(),
                fail.getResolvedByTaskId() == null ? null : "CT" + fail.getResolvedByTaskId(),
                fail.getCreatedAt());
    }
}
