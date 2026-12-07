package com.locallife.merchant.notification;

import com.locallife.coupon.support.MerchantNotificationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * {@link MerchantNotificationPort} 的 merchant 侧实现：coupon 只依赖端口，通知写入仍在这里。
 */
@Component
@RequiredArgsConstructor
public class MerchantCouponTaskNotifier implements MerchantNotificationPort {

    private final MerchantNotificationService notifications;

    @Override
    public void notifyCouponTaskFailed(Long merchantId, Long taskId, String taskTitle,
                                       int successCount, int failedCount) {
        notifications.notifyCouponTaskFailed(merchantId, taskId, taskTitle, successCount, failedCount);
    }

    @Override
    public void notifyCouponTaskDone(Long merchantId, CouponTaskDoneNotice notice) {
        notifications.notifyCouponTaskDone(merchantId, new MerchantNotificationService.CouponTaskDoneNotice(
                notice.taskId(), notice.taskTitle(), notice.partial(),
                notice.successCount(), notice.failedCount()));
    }
}
