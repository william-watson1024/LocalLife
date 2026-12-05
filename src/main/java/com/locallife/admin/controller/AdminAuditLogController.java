package com.locallife.admin.controller;

import com.locallife.admin.service.AdminAuditLogService;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 管理端操作审计日志查询（只读）。
 * <p>
 * 日志由 {@code AdminAuditInterceptor} 在管理端写操作完成后自动写入，
 * 本接口没有增删改：审计日志一旦落库就不允许通过接口修改或删除。
 * 查询本身是 GET，不会被自身记录。
 */
@RestController
@RequestMapping("/api/admin/audit-logs")
@RequiredArgsConstructor
public class AdminAuditLogController {

    private final AdminGuard adminGuard;
    private final AdminAuditLogService auditLogService;

    /**
     * 操作日志分页。
     * <p>
     * adminId 精确匹配；path 模糊匹配；success 1 成功 / 0 失败，为空表示全部；
     * from/to 是 created_at 的日期闭区间（yyyy-MM-dd，to 含当天）。
     * 排序固定 created_at DESC、id DESC。
     */
    @GetMapping
    public R<PageResult<AdminAuditLogService.AuditLogRow>> list(
            @RequestParam(required = false) Long adminId,
            @RequestParam(required = false) String path,
            @RequestParam(required = false) Integer success,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate to,
            PageQuery page) {
        adminGuard.require();
        return R.ok(auditLogService.list(adminId, path, success, from, to, page));
    }
}
