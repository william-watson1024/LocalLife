package com.locallife.notification.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.notification.UserNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端用户站内通知。
 * <p>
 * userId 只从 {@link UserContext} 取，不接受 query/body 传参：拿不到别人的 id
 * 就看不到、也改不了别人的消息。{@code /api/notifications/**} 落在
 * {@code AuthInterceptor} 的 {@code /api/**} 范围内，未登录请求在进入 controller 前就被 401 挡掉。
 */
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class UserNotificationController {

    private final UserNotificationService notificationService;

    /**
     * 我的通知，按 created_at DESC、id DESC。
     *
     * @param unreadOnly true 只看未读；不传/false 看全部
     */
    @GetMapping
    public R<PageResult<UserNotificationService.NotificationRow>> list(
            @RequestParam(required = false) Boolean unreadOnly,
            PageQuery page) {
        return R.ok(notificationService.list(
                UserContext.userId(), Boolean.TRUE.equals(unreadOnly), page));
    }

    /** 铃铛未读数，前端 30 秒轮询。 */
    @GetMapping("/unread-count")
    public R<UserNotificationService.UnreadCount> unreadCount() {
        return R.ok(notificationService.unreadCount(UserContext.userId()));
    }

    /** 单条已读；不存在或不是本人的统一 404。 */
    @PostMapping("/{id}/read")
    public R<Void> markRead(@PathVariable Long id) {
        notificationService.markRead(UserContext.userId(), id);
        return R.ok();
    }

    /** 本人全部未读置已读。 */
    @PostMapping("/read-all")
    public R<Void> markAllRead() {
        notificationService.markAllRead(UserContext.userId());
        return R.ok();
    }
}
