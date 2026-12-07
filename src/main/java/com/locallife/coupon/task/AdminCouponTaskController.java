package com.locallife.coupon.task;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 平台运营：失败任务列表、任务详情与顶部统计。
 * <p>
 * 失败明细（分页/游标/导出）在 {@link AdminCouponTaskFailController}，定点续传在
 * {@link AdminCouponTaskResumeController}；三个 Controller 共用同一路径前缀，对外 URL 不变。
 */
@RestController
@RequestMapping("/api/admin/coupon-tasks")
@RequiredArgsConstructor
public class AdminCouponTaskController {

    private final AdminGuard adminGuard;
    private final CouponTaskAdminQueryService queryService;
    private final CouponTaskAdminStatsService statsService;

    @GetMapping
    public R<PageResult<CouponTaskAdminViews.AdminCouponTaskView>> list(
            @ModelAttribute AdminCouponTaskQuery query,
            PageQuery page) {
        adminGuard.require();
        return R.ok(queryService.list(query, page));
    }

    @GetMapping("/stats")
    public R<CouponTaskAdminStatsService.AdminCouponTaskStats> stats(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime to) {
        adminGuard.require();
        return R.ok(statsService.stats(merchantId, keyword, from, to));
    }

    @GetMapping("/{id}")
    public R<CouponTaskAdminViews.AdminCouponTaskDetail> detail(@PathVariable Long id) {
        adminGuard.require();
        return R.ok(queryService.detail(id));
    }
}
