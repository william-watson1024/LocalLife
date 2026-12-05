package com.locallife.announcement.controller;

import com.locallife.announcement.entity.PlatformAnnouncement;
import com.locallife.announcement.service.PlatformAnnouncementService;
import com.locallife.auth.AdminContext;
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
 * 平台公告管理（运营 / 超级管理员）。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 控制：{@code /api/admin/announcements}
 * 已加入运营白名单，财务不可访问；这里再调 {@link AdminGuard#require()} 做纵深防御。
 * 创建人取当前管理员 {@link AdminContext#adminId()}，不接受请求体传入。
 * <p>
 * 发布不会给全平台用户群发站内信，原因见 {@link PlatformAnnouncement}。
 */
@RestController
@RequestMapping("/api/admin/announcements")
@RequiredArgsConstructor
public class AdminAnnouncementController {

    private final AdminGuard adminGuard;
    private final PlatformAnnouncementService announcementService;

    /** 分页：status 0 草稿 / 1 已发布 / 2 下线（空为全部），keyword 模糊匹配标题。 */
    @GetMapping
    public R<PageResult<PlatformAnnouncement>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(announcementService.list(status, keyword, page));
    }

    /** 新建公告：title 1-128、content 非空且不超过 5000；status 默认 0 草稿。 */
    @PostMapping
    public R<PlatformAnnouncement> create(
            @RequestBody @Valid PlatformAnnouncementService.CreateRequest req) {
        adminGuard.require();
        return R.ok(announcementService.create(req, AdminContext.adminId()));
    }

    /** 编辑公告：title/content/status 均可改；字段为 null 表示不修改。 */
    @PatchMapping("/{id}")
    public R<PlatformAnnouncement> update(
            @PathVariable Long id,
            @RequestBody @Valid PlatformAnnouncementService.UpdateRequest req) {
        adminGuard.require();
        return R.ok(announcementService.update(id, req));
    }

    /** 单独改状态：0 草稿 / 1 已发布 / 2 下线；发布时写 published_at。 */
    @PatchMapping("/{id}/status")
    public R<PlatformAnnouncement> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid PlatformAnnouncementService.UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(announcementService.updateStatus(id, req.status()));
    }
}
