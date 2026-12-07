package com.locallife.notification.controller;

import com.locallife.auth.UserContext;
import com.locallife.notification.UserNotificationService;
import com.locallife.notification.support.AbstractNotificationController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端用户站内通知。
 * <p>
 * userId 只从 {@link UserContext} 取，不接受 query/body 传参：拿不到别人的 id
 * 就看不到、也改不了别人的消息。{@code /api/notifications/**} 落在
 * {@code AuthInterceptor} 的 {@code /api/**} 范围内，未登录请求在进入 controller 前就被 401 挡掉。
 * <p>
 * 四个 endpoint 的形状与商户通知完全一致，绑定和返回包装在
 * {@link AbstractNotificationController}，这里只声明路由与身份来源。
 */
@RestController
@RequestMapping("/api/notifications")
public class UserNotificationController
        extends AbstractNotificationController<UserNotificationService.NotificationRow,
                UserNotificationService.UnreadCount> {

    public UserNotificationController(UserNotificationService notificationService) {
        super(notificationService, UserContext::userId);
    }
}
