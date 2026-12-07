package com.locallife.merchant.notification;

import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import com.locallife.payment.entity.PaymentRefund;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 复用现有 {@link MerchantOrderEvent}，在业务事务提交后给商户写站内通知。
 * <p>
 * 和 {@code MerchantOrderListener} 一样用 AFTER_COMMIT + fallbackExecution：支付/退款事务回滚时
 * 绝不能留下一条「已支付」的通知；没有事务的调用（例如运营人工处理退款单）也能收到。
 * <p>
 * 事件里没有 merchantId 的类型（人工退款完成、系统退款结算）用 orderNo 回查默认库的
 * {@code merchant_order}；查不到就跳过，不为了补一条通知去扫 orders 分片。
 * <p>
 * 监听器不在业务事务里，通知写失败只记日志；{@link MerchantNotificationService#push} 自身也吞异常。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MerchantNotificationListener {

    private final MerchantNotificationService notifications;
    private final MerchantOrderMapper merchantOrderMapper;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMerchantOrder(MerchantOrderEvent event) {
        try {
            switch (event.type()) {
                case PAID -> onPaid(event);
                case REFUND_APPLIED -> onRefundApplied(event);
                case REFUND_SETTLED -> onRefundSettled(event);
                case REFUND_MANUAL_DONE -> onRefundManualDone(event);
                // 核销成功不发通知：核销是店员自己刚做的操作，不是需要知会的异步事件
                default -> { }
            }
        } catch (Exception e) {
            log.error("[商家通知] 处理事件失败 orderNo={} type={}，不影响主流程",
                    event.orderNo(), event.type(), e);
        }
    }

    private void onPaid(MerchantOrderEvent event) {
        if (event.order() == null || event.order().getMerchantId() == null) {
            log.warn("[商家通知] 支付事件缺少商户信息，跳过 orderNo={}", event.orderNo());
            return;
        }
        String content = "套餐：" + text(event.order().getProductTitle())
                + "，金额：" + money(event.order().getPayAmount())
                + "，订单号：" + text(event.orderNo());
        notifications.push(event.order().getMerchantId(),
                new MerchantNotificationService.NotificationMessage(
                        MerchantNotification.TYPE_ORDER_PAID, "新订单已支付", content,
                        MerchantNotification.REF_ORDER, event.orderNo()));
    }

    private void onRefundApplied(MerchantOrderEvent event) {
        Long merchantId = merchantIdOf(event);
        if (merchantId == null) {
            log.warn("[商家通知] 退款申请事件找不到商户，跳过 orderNo={}", event.orderNo());
            return;
        }
        PaymentRefund refund = event.refund();
        BigDecimal amount = refund != null ? refund.getAmount()
                : (event.order() == null ? null : event.order().getPayAmount());
        String content = "订单号：" + text(event.orderNo()) + "，退款金额：" + money(amount)
                + "，请在售后中关注处理进度";
        notifications.push(merchantId, new MerchantNotificationService.NotificationMessage(
                MerchantNotification.TYPE_REFUND_APPLIED, "用户申请退款", content,
                MerchantNotification.REF_REFUND, refundRefId(event)));
    }

    private void onRefundSettled(MerchantOrderEvent event) {
        Long merchantId = merchantIdOf(event);
        if (merchantId == null) {
            log.warn("[商家通知] 退款结算事件找不到商户，跳过 orderNo={}", event.orderNo());
            return;
        }
        PaymentRefund refund = event.refund();
        String content = "订单号：" + text(event.orderNo())
                + "，退款金额：" + money(refund == null ? null : refund.getAmount())
                + "，退款已完成";
        notifications.push(merchantId, new MerchantNotificationService.NotificationMessage(
                MerchantNotification.TYPE_REFUND_SETTLED, "退款已完成", content,
                MerchantNotification.REF_REFUND, refundRefId(event)));
    }

    private void onRefundManualDone(MerchantOrderEvent event) {
        // 事件只有 orderNo，没有 merchantId：按单号点查默认库读模型，拿不到就跳过
        Long merchantId = lookupMerchantId(event.orderNo());
        if (merchantId == null) {
            log.info("[商家通知] 人工退款完成但找不到商家订单，跳过 orderNo={}", event.orderNo());
            return;
        }
        String content = "订单号：" + text(event.orderNo()) + "，平台已完成人工退款处理";
        notifications.push(merchantId, new MerchantNotificationService.NotificationMessage(
                MerchantNotification.TYPE_REFUND_MANUAL_DONE, "退款已人工处理", content,
                MerchantNotification.REF_REFUND, event.orderNo()));
    }

    /** 事件优先带订单快照；系统退款（关单/重复支付）没有订单时回查读模型。 */
    private Long merchantIdOf(MerchantOrderEvent event) {
        if (event.order() != null && event.order().getMerchantId() != null) {
            return event.order().getMerchantId();
        }
        return lookupMerchantId(event.orderNo());
    }

    private Long lookupMerchantId(String orderNo) {
        if (orderNo == null) return null;
        MerchantOrder row = merchantOrderMapper.selectById(orderNo);
        return row == null ? null : row.getMerchantId();
    }

    /** 退款通知的 refId 用退款单 id，重复结算事件能稳定命中唯一键；缺失时退回订单号。 */
    private static String refundRefId(MerchantOrderEvent event) {
        PaymentRefund refund = event.refund();
        if (refund != null && refund.getId() != null) return String.valueOf(refund.getId());
        return event.orderNo();
    }

    private static String money(BigDecimal value) {
        return value == null ? "0.00" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }
}
