package com.locallife.notification;

import com.locallife.notification.support.AbstractOrderNotificationListener;
import com.locallife.notification.support.NotificationDraft;
import com.locallife.notification.support.NotificationText;
import com.locallife.order.event.MerchantOrderEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 复用现有 {@link MerchantOrderEvent}，在业务事务提交后给<b>下单用户</b>写站内通知。
 * <p>
 * 触发时机、分发、失败兜底、正文格式和退款通知唯一键在 {@link AbstractOrderNotificationListener}；
 * 本类只处理用户关心的事件、声明措辞，并负责从订单快照里取 userId。
 * <p>
 * 事件里没有 order 的类型直接跳过：
 * <ul>
 *   <li>系统退款（关单到账/重复支付）只有退款单，没有用户侧订单状态变更，按需求不通知；</li>
 *   <li>运营人工处理退款单是商户侧事件，与用户无关。</li>
 * </ul>
 */
@Slf4j
@Component
public class UserNotificationListener extends AbstractOrderNotificationListener {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final Notice PAID = new Notice(
            UserNotification.TYPE_ORDER_PAID, "支付成功", UserNotification.REF_ORDER, "，请到店出示券码核销");
    private static final Notice REFUND_APPLIED = new Notice(
            UserNotification.TYPE_REFUND_APPLIED, "退款申请已提交",
            UserNotification.REF_REFUND, "，平台正在处理，请留意退款进度");
    private static final Notice REFUND_SETTLED = new Notice(
            UserNotification.TYPE_REFUND_SETTLED, "退款已完成",
            UserNotification.REF_REFUND, "，已原路退回，请留意到账");

    private final UserNotificationService notifications;

    public UserNotificationListener(UserNotificationService notifications) {
        super("[用户通知]");
        this.notifications = notifications;
    }

    @Override
    protected void onPaid(MerchantOrderEvent event) {
        if (!notifyPaid(userIdOf(event), event, PAID)) {
            log.debug("[用户通知] 支付事件缺少用户信息，跳过 orderNo={}", event.orderNo());
        }
    }

    @Override
    protected void onVerified(MerchantOrderEvent event) {
        Long userId = userIdOf(event);
        if (userId == null) {
            log.debug("[用户通知] 核销事件缺少用户信息，跳过 orderNo={}", event.orderNo());
            return;
        }
        String content = "套餐：" + NotificationText.text(event.order().getProductTitle())
                + "，订单号：" + NotificationText.text(event.orderNo())
                + "，核销时间：" + time(event.order().getVerifiedAt())
                + "，感谢使用";
        notifications.push(userId, new UserNotificationService.NotificationMessage(
                UserNotification.TYPE_ORDER_VERIFIED, "核销成功", content,
                UserNotification.REF_ORDER, event.orderNo()));
    }

    @Override
    protected void onRefundApplied(MerchantOrderEvent event) {
        if (!notifyRefundApplied(userIdOf(event), event, REFUND_APPLIED)) {
            log.debug("[用户通知] 退款申请事件缺少用户信息，跳过 orderNo={}", event.orderNo());
        }
    }

    @Override
    protected void onRefundSettled(MerchantOrderEvent event) {
        // 系统退款（关单/重复支付）order 为空：没有用户侧订单，不发用户通知
        if (!notifyRefundSettled(userIdOf(event), event, REFUND_SETTLED)) {
            log.debug("[用户通知] 退款结算事件缺少用户信息，跳过 orderNo={}", event.orderNo());
        }
    }

    @Override
    protected void send(Long userId, NotificationDraft draft) {
        notifications.push(userId, new UserNotificationService.NotificationMessage(
                draft.type(), draft.title(), draft.content(), draft.refType(), draft.refId()));
    }

    /** 事件快照必须同时有订单和用户；缺一个就不猜，直接跳过。 */
    private static Long userIdOf(MerchantOrderEvent event) {
        if (event.order() == null) return null;
        return event.order().getUserId();
    }

    private static String time(LocalDateTime value) {
        return value == null ? "—" : value.format(TIME);
    }
}
