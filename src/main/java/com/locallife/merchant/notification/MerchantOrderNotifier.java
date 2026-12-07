package com.locallife.merchant.notification;

import com.locallife.order.service.MerchantNotificationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * {@link MerchantNotificationPort} 的 merchant 侧实现：order 只依赖端口，通知写入仍在这里。
 */
@Component
@RequiredArgsConstructor
public class MerchantOrderNotifier implements MerchantNotificationPort {

    private final MerchantNotificationService notifications;

    @Override
    public void notifyVerifyConflict(Long merchantId, String orderNo) {
        notifications.notifyVerifyConflict(merchantId, orderNo);
    }
}
