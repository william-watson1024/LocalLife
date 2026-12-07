package com.locallife.coupon.task;

import com.locallife.common.security.AdminContext;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

/** 平台运营：失败任务查询、任务详情、失败明细分页/导出、定点续传。 */
@RestController
@RequestMapping("/api/admin/coupon-tasks")
@RequiredArgsConstructor
public class AdminCouponTaskController {

    public record ResumeReq(Integer resumeFromRow, Integer resumeFromBatch) {}

    private final AdminGuard adminGuard;
    private final CouponTaskFollowUpService followUpService;
    private final CouponTaskAdminQueryService queryService;

    @GetMapping
    public R<PageResult<CouponTaskAdminQueryService.AdminCouponTaskView>> list(
            @ModelAttribute AdminCouponTaskQuery query,
            PageQuery page) {
        adminGuard.require();
        return R.ok(queryService.list(query, page));
    }

    @GetMapping("/stats")
    public R<CouponTaskAdminQueryService.AdminCouponTaskStats> stats(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime to) {
        adminGuard.require();
        return R.ok(queryService.stats(merchantId, keyword, from, to));
    }

    @GetMapping("/{id}")
    public R<CouponTaskAdminQueryService.AdminCouponTaskDetail> detail(@PathVariable Long id) {
        adminGuard.require();
        return R.ok(queryService.detail(id));
    }

    @GetMapping("/{id}/failures")
    public R<PageResult<CouponTaskAdminQueryService.AdminCouponTaskFailView>> failures(
            @PathVariable Long id,
            @RequestParam(required = false) Integer status,
            PageQuery page) {
        adminGuard.require();
        return R.ok(queryService.failures(id, status, page));
    }

    @GetMapping("/{id}/failures/cursor")
    public R<CursorPageResult<CouponTaskAdminQueryService.AdminCouponTaskFailView>> failuresCursor(
            @PathVariable Long id,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String cursor,
            PageQuery page) {
        adminGuard.require();
        return R.ok(queryService.failuresCursor(id, status, cursor, page));
    }

    @GetMapping("/{id}/failures/export")
    public void exportFailures(@PathVariable Long id,
                               @RequestParam(required = false) Integer status,
                               HttpServletResponse response) throws IOException {
        adminGuard.require();
        CouponTask task = queryService.requireTask(id);
        List<CouponTaskFail> fails = queryService.allFailures(id, status);
        CouponTaskFailExcelWriter.write(response, task.getTaskNo(), fails);
    }

    @PostMapping("/{id}/resume")
    public R<CouponTask> resume(@PathVariable Long id, @RequestBody(required = false) ResumeReq req) {
        adminGuard.require();
        Integer row = req == null ? null : req.resumeFromRow();
        Integer batch = req == null ? null : req.resumeFromBatch();
        // 续传子任务的 created_by 记录管理端 admin_user.id（运营/超管都会落审计）
        return R.ok(followUpService.adminResume(id, row, batch, AdminContext.adminId()));
    }
}
