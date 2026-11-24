package com.locallife.coupon.task;

import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 平台运营定点续传；商家侧不暴露行号输入。 */
@RestController
@RequestMapping("/api/admin/coupon-tasks")
@RequiredArgsConstructor
public class AdminCouponTaskController {

    public record ResumeReq(Integer resumeFromRow, Integer resumeFromBatch) {}

    private final AdminGuard adminGuard;
    private final CouponTaskFollowUpService followUpService;

    @PostMapping("/{id}/resume")
    public R<CouponTask> resume(@PathVariable Long id, @RequestBody(required = false) ResumeReq req) {
        adminGuard.require();
        Integer row = req == null ? null : req.resumeFromRow();
        Integer batch = req == null ? null : req.resumeFromBatch();
        return R.ok(followUpService.adminResume(id, row, batch, UserContext.userId()));
    }
}
