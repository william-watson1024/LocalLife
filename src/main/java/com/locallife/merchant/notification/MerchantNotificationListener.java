package com.locallife.merchant.notification;

import com.locallife.notification.support.AbstractOrderNotificationListener;
import com.locallife.notification.support.NotificationDraft;
import com.locallife.notification.support.NotificationText;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 复用现有 {@link MerchantOrderEvent}，在业务事务提交后给商户写站内通知。
 * <p>
 * 触发时机、分发、失败兜底、正文格式和退款通知唯一键在 {@link AbstractOrderNotificationListener}；
 * 本类只处理商户关心的事件、声明措辞，并负责从订单快照或读模型里取 merchantId。
 * <p>
 * 事件里没有 merchantId 的类型（人工退款完成、系统退款结算）用 orderNo 回查默认库的
 * {@code merchant_order}；查不到就跳过，不为了补一条通知去扫 orders 分片。
 */
@Slf4j
@Component
public class MerchantNotificationListener extends AbstractOrderNotificationListener {

    private static final Notice PAID = new Notice(
            MerchantNotification.TYPE_ORDER_PAID, "新订单已支付", MerchantNotification.REF_ORDER, "");
    private static final Notice REFUND_APPLIED = new Notice(
            MerchantNotification.TYPE_REFUND_APPLIED, "用户申请退款",
            MerchantNotification.REF_REFUND, "，请在售后中关注处理进度");
    private static final Notice REFUND_SETTLED = new Notice(
            MerchantNotification.TYPE_REFUND_SETTLED, "退款已完成",
            MerchantNotification.REF_REFUND, "，退款已完成");

    private final MerchantNotificationService notifications;
    private final MerchantOrderMapper merchantOrderMapper;

    public MerchantNotificationListener(MerchantNotificationService notifications,
                                        MerchantOrderMapper merchantOrderMapper) {
        super("[商家通知]");
        this.notifications = notifications;
        this.merchantOrderMapper = merchantOrderMapper;
    }

    @Override
    protected void onPaid(MerchantOrderEvent event) {
        Long merchantId = event.order() == null ? null : event.order().getMerchantId();
        if (!notifyPaid(merchantId, event, PAID)) {
            log.warn("[商家通知] 支付事件缺少商户信息，跳过 orderNo={}", event.orderNo());
        }
    }

    @Override
    protected void onRefundApplied(MerchantOrderEvent event) {
        if (!notifyRefundApplied(merchantIdOf(event), event, REFUND_APPLIED)) {
            log.warn("[商家通知] 退款申请事件找不到商户，跳过 orderNo={}", event.orderNo());
        }
    }

    @Override
    protected void onRefundSettled(MerchantOrderEvent event) {
        if (!notifyRefundSettled(merchantIdOf(event), event, REFUND_SETTLED)) {
            log.warn("[商家通知] 退款结算事件找不到商户，跳过 orderNo={}", event.orderNo());
        }
    }

    @Override
    protected void onRefundManualDone(MerchantOrderEvent event) {
        // 事件只有 orderNo，没有 merchantId：按单号点查默认库读模型，拿不到就跳过
        Long merchantId = lookupMerchantId(event.orderNo());
        if (merchantId == null) {
            log.info("[商家通知] 人工退款完成但找不到商家订单，跳过 orderNo={}", event.orderNo());
            return;
        }
        notifications.push(merchantId, new MerchantNotificationService.NotificationMessage(
                MerchantNotification.TYPE_REFUND_MANUAL_DONE, "退款已人工处理",
                "订单号：" + NotificationText.text(event.orderNo()) + "，平台已完成人工退款处理",
                MerchantNotification.REF_REFUND, event.orderNo()));
    }

    @Override
    protected void send(Long merchantId, NotificationDraft draft) {
        notifications.push(merchantId, new MerchantNotificationService.NotificationMessage(
                draft.type(), draft.title(), draft.content(), draft.refType(), draft.refId()));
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
}
