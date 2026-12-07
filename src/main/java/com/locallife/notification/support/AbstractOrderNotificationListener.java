package com.locallife.notification.support;

import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.service.PaymentRefundQuery.RefundSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;

/**
 * 订单事件站内通知的公共骨架：事务提交后按事件类型分发，通知正文与退款通知的 refId 统一生成。
 * <p>
 * 商户通知和用户通知消费同一个 {@link MerchantOrderEvent}，触发时机（{@code AFTER_COMMIT} +
 * {@code fallbackExecution}：业务事务回滚时绝不能留下通知，没有事务的调用也能收到）、失败兜底、
 * 正文格式与唯一键规则都相同；不同只是收件人来源、日志措辞和文案。子类因此只做三件事：
 * 覆盖自己要通知的事件类型、声明每条通知的措辞（{@link Notice}）、实现 {@link #send} 把通知交给
 * 各自的 notification service。
 * <p>
 * 收件人是否齐全由子类判断：事件里没有 order/收件人的类型（系统退款、人工退款等）各域处理方式不同，
 * 这里不替子类猜；发送失败也只记日志，不影响主流程。
 */
@Slf4j
public abstract class AbstractOrderNotificationListener {

    private final String logTag;

    protected AbstractOrderNotificationListener(String logTag) {
        this.logTag = logTag;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMerchantOrder(MerchantOrderEvent event) {
        try {
            switch (event.type()) {
                case PAID -> onPaid(event);
                case VERIFIED -> onVerified(event);
                case REFUND_APPLIED -> onRefundApplied(event);
                case REFUND_SETTLED -> onRefundSettled(event);
                case REFUND_MANUAL_DONE -> onRefundManualDone(event);
            }
        } catch (Exception e) {
            log.error("{} 处理事件失败 orderNo={} type={}，不影响主流程",
                    logTag, event.orderNo(), event.type(), e);
        }
    }

    /** 订单支付成功；不需要通知的域保持空实现。 */
    protected void onPaid(MerchantOrderEvent event) { }

    /** 订单核销成功。 */
    protected void onVerified(MerchantOrderEvent event) { }

    /** 用户申请退款。 */
    protected void onRefundApplied(MerchantOrderEvent event) { }

    /** 退款结算完成。 */
    protected void onRefundSettled(MerchantOrderEvent event) { }

    /** 运营人工处理完退款单。 */
    protected void onRefundManualDone(MerchantOrderEvent event) { }

    /** 把一条通知交给本域的 notification service；收件人来源不同，写入方式相同。 */
    protected abstract void send(Long recipientId, NotificationDraft draft);

    /**
     * 支付通知：套餐、金额、订单号与引用。
     *
     * @return false 表示收件人缺失、没有发送，由子类按自己的措辞记日志
     */
    protected final boolean notifyPaid(Long recipientId, MerchantOrderEvent event, Notice notice) {
        if (recipientId == null) return false;
        send(recipientId, new NotificationDraft(notice.type(), notice.title(),
                paidContent(event, notice.suffix()), notice.refType(), event.orderNo()));
        return true;
    }

    /**
     * 退款申请通知：金额优先取退款单，退款单缺失时退回订单支付金额。
     *
     * @return false 表示收件人缺失、没有发送
     */
    protected final boolean notifyRefundApplied(Long recipientId, MerchantOrderEvent event, Notice notice) {
        if (recipientId == null) return false;
        RefundSnapshot refund = event.refund();
        BigDecimal amount = refund != null ? refund.amount()
                : (event.order() == null ? null : event.order().getPayAmount());
        send(recipientId, new NotificationDraft(notice.type(), notice.title(),
                refundContent(event.orderNo(), amount, notice.suffix()), notice.refType(), refundRefId(event)));
        return true;
    }

    /**
     * 退款结算通知：金额只认退款单，系统退款没有订单快照。
     *
     * @return false 表示收件人缺失、没有发送
     */
    protected final boolean notifyRefundSettled(Long recipientId, MerchantOrderEvent event, Notice notice) {
        if (recipientId == null) return false;
        RefundSnapshot refund = event.refund();
        send(recipientId, new NotificationDraft(notice.type(), notice.title(),
                refundContent(event.orderNo(), refund == null ? null : refund.amount(), notice.suffix()),
                notice.refType(), refundRefId(event)));
        return true;
    }

    /** 支付通知正文：套餐、金额、订单号；后缀由各域补充（例如到店核销提示）。 */
    private static String paidContent(MerchantOrderEvent event, String suffix) {
        return "套餐：" + NotificationText.text(event.order().getProductTitle())
                + "，金额：" + NotificationText.money(event.order().getPayAmount())
                + "，订单号：" + NotificationText.text(event.orderNo()) + suffix;
    }

    /** 退款通知正文：订单号、退款金额；后缀说明当前处理进度。 */
    private static String refundContent(String orderNo, BigDecimal amount, String suffix) {
        return "订单号：" + NotificationText.text(orderNo)
                + "，退款金额：" + NotificationText.money(amount) + suffix;
    }

    /** 退款通知的 refId 用退款单 id，重复结算事件能稳定命中唯一键；缺失时退回订单号。 */
    private static String refundRefId(MerchantOrderEvent event) {
        RefundSnapshot refund = event.refund();
        if (refund != null && refund.id() != null) return String.valueOf(refund.id());
        return event.orderNo();
    }

    /** 一条通知的措辞：类型、标题、引用类型与正文后缀。两个域的差别收敛在这四个值上。 */
    public record Notice(String type, String title, String refType, String suffix) {}
}
