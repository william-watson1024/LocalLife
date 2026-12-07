package com.locallife.announcement.controller;

import com.locallife.announcement.entity.PlatformAnnouncement;
import com.locallife.announcement.service.PlatformAnnouncementService;
import com.locallife.common.security.AdminContext;
import com.locallife.common.security.AdminGuard;
import com.locallife.common.web.AdminContentController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台公告管理（运营 / 超级管理员）。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 控制：{@code /api/admin/announcements}
 * 已加入运营白名单，财务不可访问；分页 / 新建 / 编辑 / 改状态四个端点由
 * {@link AdminContentController} 统一处理，每个请求都调 {@link AdminGuard#require()} 做纵深防御。
 * 创建人取当前管理员 {@link AdminContext#adminId()}，不接受请求体传入。
 * <p>
 * 发布不会给全平台用户群发站内信，原因见 {@link PlatformAnnouncement}。
 */
@RestController
@RequestMapping("/api/admin/announcements")
public class AdminAnnouncementController extends AdminContentController<PlatformAnnouncement,
        PlatformAnnouncementService.CreateRequest,
        PlatformAnnouncementService.UpdateRequest,
        PlatformAnnouncementService.UpdateStatusRequest> {

    public AdminAnnouncementController(AdminGuard adminGuard,
                                       PlatformAnnouncementService announcementService) {
        super(adminGuard, announcementService::list,
                req -> announcementService.create(req, AdminContext.adminId()),
                announcementService::update,
                (id, req) -> announcementService.updateStatus(id, req.status()));
    }
}
