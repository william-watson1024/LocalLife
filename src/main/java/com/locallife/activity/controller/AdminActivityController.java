package com.locallife.activity.controller;

import com.locallife.activity.entity.PlatformActivity;
import com.locallife.activity.service.PlatformActivityService;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台活动管理（运营 / 超级管理员）。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 控制：{@code /api/admin/activities}
 * 已加入运营白名单，财务不可访问；这里再调 {@link AdminGuard#require()} 做纵深防御。
 * 写操作由 {@code AdminAuditInterceptor} 统一落审计日志。
 */
@RestController
@RequestMapping("/api/admin/activities")
@RequiredArgsConstructor
public class AdminActivityController {

    private final AdminGuard adminGuard;
    private final PlatformActivityService activityService;

    /** 分页：status 0 草稿 / 1 上线 / 2 下线（空为全部），keyword 模糊匹配标题。 */
    @GetMapping
    public R<PageResult<PlatformActivity>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(activityService.list(status, keyword, page));
    }

    /** 新建活动：title 1-64、type BANNER/ACTIVITY、sortNo 0-9999、startAt &lt;= endAt。 */
    @PostMapping
    public R<PlatformActivity> create(@RequestBody @Valid PlatformActivityService.CreateRequest req) {
        adminGuard.require();
        return R.ok(activityService.create(req));
    }

    /**
     * 编辑活动：所有字段都可改；字段为 null 表示不修改，可选文本传空串表示清空。
     * startAt/endAt 接受 yyyy-MM-dd HH:mm:ss 或 ISO 格式，传空串表示清空该时间限制。
     */
    @PatchMapping("/{id}")
    public R<PlatformActivity> update(
            @PathVariable Long id,
            @RequestBody @Valid PlatformActivityService.UpdateRequest req) {
        adminGuard.require();
        return R.ok(activityService.update(id, req));
    }

    /** 单独改状态：0 草稿 / 1 上线 / 2 下线。 */
    @PatchMapping("/{id}/status")
    public R<PlatformActivity> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid PlatformActivityService.UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(activityService.updateStatus(id, req.status()));
    }
}
