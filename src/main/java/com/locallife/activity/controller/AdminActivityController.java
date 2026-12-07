package com.locallife.activity.controller;

import com.locallife.activity.entity.PlatformActivity;
import com.locallife.activity.service.PlatformActivityService;
import com.locallife.common.security.AdminGuard;
import com.locallife.common.web.AdminContentController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台活动管理（运营 / 超级管理员）。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 控制：{@code /api/admin/activities}
 * 已加入运营白名单，财务不可访问；分页 / 新建 / 编辑 / 改状态四个端点由
 * {@link AdminContentController} 统一处理，每个请求都调 {@link AdminGuard#require()} 做纵深防御。
 * 写操作由 {@code AdminAuditInterceptor} 统一落审计日志。
 */
@RestController
@RequestMapping("/api/admin/activities")
public class AdminActivityController extends AdminContentController<PlatformActivity,
        PlatformActivityService.CreateRequest,
        PlatformActivityService.UpdateRequest,
        PlatformActivityService.UpdateStatusRequest> {

    public AdminActivityController(AdminGuard adminGuard, PlatformActivityService activityService) {
        super(adminGuard, activityService::list, activityService::create, activityService::update,
                (id, req) -> activityService.updateStatus(id, req.status()));
    }
}
