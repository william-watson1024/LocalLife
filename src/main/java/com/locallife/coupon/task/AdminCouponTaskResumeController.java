package com.locallife.coupon.task;

import com.locallife.common.api.R;
import com.locallife.common.security.AdminContext;
import com.locallife.common.security.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 平台运营：失败任务或中断任务的定点续传（按行/按批次）。 */
@RestController
@RequestMapping("/api/admin/coupon-tasks")
@RequiredArgsConstructor
public class AdminCouponTaskResumeController {

    public record ResumeReq(Integer resumeFromRow, Integer resumeFromBatch) {}

    private final AdminGuard adminGuard;
    private final CouponTaskFollowUpService followUpService;

    @PostMapping("/{id}/resume")
    public R<CouponTask> resume(@PathVariable Long id, @RequestBody(required = false) ResumeReq req) {
        adminGuard.require();
        Integer row = req == null ? null : req.resumeFromRow();
        Integer batch = req == null ? null : req.resumeFromBatch();
        // 续传子任务的 created_by 记录管理端 admin_user.id（运营/超管都会落审计）
        return R.ok(followUpService.adminResume(id, row, batch, AdminContext.adminId()));
    }
}
