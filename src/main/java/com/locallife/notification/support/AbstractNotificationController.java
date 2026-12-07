package com.locallife.notification.support;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.function.Supplier;

/**
 * 站内通知 HTTP 接口的公共骨架：列表、未读数、单条已读、全部已读。
 * <p>
 * 商户通知和用户通知的路由前缀、返回结构完全一致，只有「收件人从哪个上下文取」不同，
 * 所以参数绑定与返回包装在这里定义一次；子类只声明路由并把收件人来源绑定到上下文，
 * 不重复写四个几乎相同的 endpoint。
 */
public abstract class AbstractNotificationController<ROW, UNREAD> {

    private final AbstractNotificationService<?, ROW, UNREAD> notifications;
    private final Supplier<Long> recipientId;

    protected AbstractNotificationController(AbstractNotificationService<?, ROW, UNREAD> notifications,
                                             Supplier<Long> recipientId) {
        this.notifications = notifications;
        this.recipientId = recipientId;
    }

    /**
     * 列表，按 created_at DESC、id DESC。
     *
     * @param unreadOnly true 只看未读；不传/false 看全部
     */
    @GetMapping
    public R<PageResult<ROW>> list(
            @RequestParam(required = false) Boolean unreadOnly,
            PageQuery page) {
        return R.ok(notifications.list(
                recipientId.get(), Boolean.TRUE.equals(unreadOnly), page));
    }

    /** 铃铛未读数，前端 30 秒轮询。 */
    @GetMapping("/unread-count")
    public R<UNREAD> unreadCount() {
        return R.ok(notifications.unreadCount(recipientId.get()));
    }

    /** 单条已读；不存在或不是本人的统一 404。 */
    @PostMapping("/{id}/read")
    public R<Void> markRead(@PathVariable Long id) {
        notifications.markRead(recipientId.get(), id);
        return R.ok();
    }

    /** 全部未读置已读。 */
    @PostMapping("/read-all")
    public R<Void> markAllRead() {
        notifications.markAllRead(recipientId.get());
        return R.ok();
    }
}
