package com.locallife.notification;

import com.locallife.coupon.event.CouponIssuedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 优惠券到账 → 用户站内通知。
 * <p>
 * 用 AFTER_COMMIT + fallbackExecution：领券/秒杀落库的事务回滚时不能留下「券到账」；
 * 没有事务的调用（批量发券的补写路径）也能收到。事件本身带齐券 id 和券名，
 * 监听器不查券表、不碰分片库。
 * <p>
 * 通知写失败只记日志：券已经发到用户账户，一条站内信丢了不影响用券。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponIssuedNotificationListener {

    private final UserNotificationService notifications;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onIssued(CouponIssuedEvent event) {
        try {
            notifications.pushCouponReceived(event.userId(), event.userCouponId(),
                    event.templateId(), event.couponTitle());
        } catch (Exception e) {
            log.error("[用户通知] 券到账通知写入失败 userId={} couponId={} templateId={}，不影响发券",
                    event.userId(), event.userCouponId(), event.templateId(), e);
        }
    }
}
