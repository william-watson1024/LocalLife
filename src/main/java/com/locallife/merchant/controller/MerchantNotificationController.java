package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.merchant.notification.MerchantNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户站内通知。店长/店员都可访问（{@code MerchantPermissionInterceptor} 对该前缀整段放行）。
 * <p>
 * merchantId 只从 {@link MerchantContext} 取，不接受 query/body 传参：
 * 通知按商户共享，但拿不到别家的 id 就看不到别家的消息。
 */
@RestController
@RequestMapping("/api/merchant/notifications")
@RequiredArgsConstructor
public class MerchantNotificationController {

    private final MerchantNotificationService notificationService;

    /**
     * @param unreadOnly true 只看未读；不传/false 看全部
     */
    @GetMapping
    public R<PageResult<MerchantNotificationService.NotificationRow>> list(
            @RequestParam(required = false) Boolean unreadOnly,
            PageQuery page) {
        return R.ok(notificationService.list(
                MerchantContext.merchantId(), Boolean.TRUE.equals(unreadOnly), page));
    }

    /** 铃铛未读数，前端 30 秒轮询。 */
    @GetMapping("/unread-count")
    public R<MerchantNotificationService.UnreadCount> unreadCount() {
        return R.ok(notificationService.unreadCount(MerchantContext.merchantId()));
    }

    /** 单条已读；不存在或不是本店统一 404。 */
    @PostMapping("/{id}/read")
    public R<Void> markRead(@PathVariable Long id) {
        notificationService.markRead(MerchantContext.merchantId(), id);
        return R.ok();
    }

    /** 本店全部未读置已读。 */
    @PostMapping("/read-all")
    public R<Void> markAllRead() {
        notificationService.markAllRead(MerchantContext.merchantId());
        return R.ok();
    }
}
