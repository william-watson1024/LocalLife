package com.locallife.coupon.task;

import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

/** 平台运营：失败明细的分页、游标分页与 Excel 导出。 */
@RestController
@RequestMapping("/api/admin/coupon-tasks")
@RequiredArgsConstructor
public class AdminCouponTaskFailController {

    private final AdminGuard adminGuard;
    private final CouponTaskAdminQueryService queryService;
    private final CouponTaskFailAdminQueryService failQueryService;

    @GetMapping("/{id}/failures")
    public R<PageResult<CouponTaskAdminViews.AdminCouponTaskFailView>> failures(
            @PathVariable Long id,
            @RequestParam(required = false) Integer status,
            PageQuery page) {
        adminGuard.require();
        return R.ok(failQueryService.failures(id, status, page));
    }

    @GetMapping("/{id}/failures/cursor")
    public R<CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView>> failuresCursor(
            @PathVariable Long id,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String cursor,
            PageQuery page) {
        adminGuard.require();
        return R.ok(failQueryService.failuresCursor(id, status, cursor, page));
    }

    @GetMapping("/{id}/failures/export")
    public void exportFailures(@PathVariable Long id,
                               @RequestParam(required = false) Integer status,
                               HttpServletResponse response) throws IOException {
        adminGuard.require();
        CouponTask task = queryService.requireTask(id);
        List<CouponTaskFail> fails = failQueryService.allFailures(id, status);
        CouponTaskFailExcelWriter.write(response, task.getTaskNo(), fails);
    }
}
