package com.locallife.notification;

import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.payment.entity.PaymentRefund;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 复用现有 {@link MerchantOrderEvent}，在业务事务提交后给<b>下单用户</b>写站内通知。
 * <p>
 * 和 {@code MerchantOrderListener} / 商户通知一样用 AFTER_COMMIT + fallbackExecution：
 * 支付/退款事务回滚时绝不能留下一条「已支付」的通知；没有事务的调用也能收到。
 * <p>
 * 事件里没有 order 或 userId 的类型直接跳过：
 * <ul>
 *   <li>系统退款（关单到账/重复支付）只有退款单，没有用户侧订单状态变更，按需求不通知；</li>
 *   <li>运营人工处理退款单是商户侧事件，与用户无关。</li>
 * </ul>
 * 监听器不在业务事务里，通知写失败只记日志；{@link UserNotificationService#push} 自身也吞异常。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserNotificationListener {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final UserNotificationService notifications;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMerchantOrder(MerchantOrderEvent event) {
        try {
            switch (event.type()) {
                case PAID -> onPaid(event);
                case VERIFIED -> onVerified(event);
                case REFUND_APPLIED -> onRefundApplied(event);
                case REFUND_SETTLED -> onRefundSettled(event);
                // 人工退款完成是平台处理商户退款单的侧写，C 端用户不需要额外消息
                case REFUND_MANUAL_DONE -> { }
            }
        } catch (Exception e) {
            log.error("[用户通知] 处理事件失败 orderNo={} type={}，不影响主流程",
                    event.orderNo(), event.type(), e);
        }
    }

    private void onPaid(MerchantOrderEvent event) {
        Long userId = userIdOf(event);
        if (userId == null) {
            log.debug("[用户通知] 支付事件缺少用户信息，跳过 orderNo={}", event.orderNo());
            return;
        }
        String content = "套餐：" + text(event.order().getProductTitle())
                + "，金额：" + money(event.order().getPayAmount())
                + "，订单号：" + text(event.orderNo())
                + "，请到店出示券码核销";
        notifications.push(userId, new UserNotificationService.NotificationMessage(
                UserNotification.TYPE_ORDER_PAID, "支付成功", content,
                UserNotification.REF_ORDER, event.orderNo()));
    }

    private void onVerified(MerchantOrderEvent event) {
        Long userId = userIdOf(event);
        if (userId == null) {
            log.debug("[用户通知] 核销事件缺少用户信息，跳过 orderNo={}", event.orderNo());
            return;
        }
        String content = "套餐：" + text(event.order().getProductTitle())
                + "，订单号：" + text(event.orderNo())
                + "，核销时间：" + time(event.order().getVerifiedAt())
                + "，感谢使用";
        notifications.push(userId, new UserNotificationService.NotificationMessage(
                UserNotification.TYPE_ORDER_VERIFIED, "核销成功", content,
                UserNotification.REF_ORDER, event.orderNo()));
    }

    private void onRefundApplied(MerchantOrderEvent event) {
        Long userId = userIdOf(event);
        if (userId == null) {
            log.debug("[用户通知] 退款申请事件缺少用户信息，跳过 orderNo={}", event.orderNo());
            return;
        }
        PaymentRefund refund = event.refund();
        BigDecimal amount = refund != null ? refund.getAmount() : event.order().getPayAmount();
        String content = "订单号：" + text(event.orderNo())
                + "，退款金额：" + money(amount)
                + "，平台正在处理，请留意退款进度";
        notifications.push(userId, new UserNotificationService.NotificationMessage(
                UserNotification.TYPE_REFUND_APPLIED, "退款申请已提交", content,
                UserNotification.REF_REFUND, refundRefId(event)));
    }

    private void onRefundSettled(MerchantOrderEvent event) {
        // 系统退款（关单/重复支付）order 为空：没有用户侧订单，不发用户通知
        Long userId = userIdOf(event);
        if (userId == null) {
            log.debug("[用户通知] 退款结算事件缺少用户信息，跳过 orderNo={}", event.orderNo());
            return;
        }
        PaymentRefund refund = event.refund();
        String content = "订单号：" + text(event.orderNo())
                + "，退款金额：" + money(refund == null ? null : refund.getAmount())
                + "，已原路退回，请留意到账";
        notifications.push(userId, new UserNotificationService.NotificationMessage(
                UserNotification.TYPE_REFUND_SETTLED, "退款已完成", content,
                UserNotification.REF_REFUND, refundRefId(event)));
    }

    /** 事件快照必须同时有订单和用户；缺一个就不猜，直接跳过。 */
    private static Long userIdOf(MerchantOrderEvent event) {
        if (event.order() == null) return null;
        return event.order().getUserId();
    }

    /** 退款通知的 refId 用退款单 id，重复结算事件能稳定命中唯一键；缺失时退回订单号。 */
    private static String refundRefId(MerchantOrderEvent event) {
        PaymentRefund refund = event.refund();
        if (refund != null && refund.getId() != null) return String.valueOf(refund.getId());
        return event.orderNo();
    }

    private static String time(LocalDateTime value) {
        return value == null ? "—" : value.format(TIME);
    }

    private static String money(BigDecimal value) {
        return value == null ? "0.00" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }
}
