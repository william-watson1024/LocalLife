package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.merchant.notification.MerchantNotificationService;
import com.locallife.notification.support.AbstractNotificationController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户站内通知。店长/店员都可访问（{@code MerchantPermissionInterceptor} 对该前缀整段放行）。
 * <p>
 * merchantId 只从 {@link MerchantContext} 取，不接受 query/body 传参：
 * 通知按商户共享，但拿不到别家的 id 就看不到别家的消息。
 * <p>
 * 四个 endpoint 的形状与用户通知完全一致，绑定和返回包装在
 * {@link AbstractNotificationController}，这里只声明路由与身份来源。
 */
@RestController
@RequestMapping("/api/merchant/notifications")
public class MerchantNotificationController
        extends AbstractNotificationController<MerchantNotificationService.NotificationRow,
                MerchantNotificationService.UnreadCount> {

    public MerchantNotificationController(MerchantNotificationService notificationService) {
        super(notificationService, MerchantContext::merchantId);
    }
}
