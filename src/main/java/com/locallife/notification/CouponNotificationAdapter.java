package com.locallife.notification;

import com.locallife.coupon.support.CouponNotificationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * {@link CouponNotificationPort} 的 notification 侧实现：coupon 只依赖端口，通知写入仍在这里。
 */
@Component
@RequiredArgsConstructor
public class CouponNotificationAdapter implements CouponNotificationPort {

    private final UserNotificationService notifications;

    @Override
    public void pushReceived(Long userId, Long userCouponId, Long templateId, String couponTitle) {
        notifications.pushCouponReceived(userId, userCouponId, templateId, couponTitle);
    }

    @Override
    public void pushReceivedBatch(Long templateId, String couponTitle, List<Receipt> receipts) {
        if (receipts == null || receipts.isEmpty()) {
            return;
        }
        List<UserNotificationService.CouponReceipt> rows = receipts.stream()
                .map(receipt -> new UserNotificationService.CouponReceipt(
                        receipt.userId(), receipt.userCouponId()))
                .toList();
        notifications.pushCouponReceivedBatch(templateId, couponTitle, rows);
    }
}
