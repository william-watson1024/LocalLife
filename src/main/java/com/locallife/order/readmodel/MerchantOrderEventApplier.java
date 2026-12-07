package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.service.PaymentRefundQuery.RefundSnapshot;

import java.util.Objects;

/**
 * 商家订单事件 → 读模型的公共写入流程。
 * <p>
 * 管理端索引和商家订单两个读模型对 {@link MerchantOrderEvent} 的分支、写入顺序和退款兜底完全一致，
 * 区别只在「造哪一行、写哪个 mapper」；这些由子类实现，事件分发只写一份，避免两边漂移。
 * <p>
 * 不吞异常：写失败由调用方决定记日志还是整轮重试。
 *
 * @param <R> 读模型行类型
 */
abstract class MerchantOrderEventApplier<R> {

    /** 事件分发：同一事件类型在两个读模型上的写入顺序与条件必须一致。 */
    public final void apply(MerchantOrderEvent event) {
        switch (event.type()) {
            case PAID -> upsert(fromOrder(event.order(), Order.PAID));
            case VERIFIED -> upsert(fromOrder(event.order(), Order.VERIFIED));
            case REFUND_APPLIED -> upsert(fromRefund(event.order(), Order.REFUNDING, event.refund()));
            case REFUND_SETTLED -> {
                if (event.order() != null) {
                    upsert(fromRefund(event.order(), Order.REFUNDED, event.refund()));
                } else {
                    // 系统退款（关单到账/重复支付）没有订单快照：不改变订单状态，只刷新退款字段；
                    // 两个读模型一致：只有 70 退款中才顺带推进到 80。
                    markRefundSettled(event.orderNo(), requireRefund(event.refund()));
                }
            }
            case REFUND_MANUAL_DONE -> markRefundManualDone(event.orderNo());
        }
    }

    /** 订单快照 → 读模型行；订单状态取事件对应的目标状态，其余列来自快照。 */
    abstract R fromOrder(Order order, int orderStatus);

    /** 退款事件：订单快照 + 退款单，退款三列写进读模型。 */
    abstract R fromRefund(Order order, int orderStatus, RefundSnapshot refund);

    abstract void upsert(R row);

    abstract void markRefundSettled(String orderNo, RefundSnapshot refund);

    abstract void markRefundManualDone(String orderNo);

    private static RefundSnapshot requireRefund(RefundSnapshot refund) {
        return Objects.requireNonNull(refund, "系统退款事件缺少退款单");
    }
}
