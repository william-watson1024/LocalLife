package com.locallife.order.event;

import com.locallife.order.entity.Order;
import com.locallife.order.service.PaymentRefundQuery.RefundSnapshot;

/**
 * 商家订单读模型的写入事件：业务事务提交后，把这一笔同步到默认库的 {@code merchant_order}。
 * <p>
 * 只带快照（Order / RefundSnapshot），不带任何 Mapper：监听器可能在事务提交后执行，
 * 不能假设原实体还 attach 在会话上。订单字段由发布方在发布前补好：
 * 支付事件写 status=20 与 paid_at，核销事件写 status=60 与 verified_at，
 * 退款申请/结算事件写 status=70/80 与退款单状态。
 * <p>
 * 事件放在 order 包，后续商家通知、结算等按 merchant_id 的消费分支可以直接复用。
 */
public record MerchantOrderEvent(String orderNo, Order order, RefundSnapshot refund, Type type) {

    public enum Type {
        /** 支付成功：订单 10 → 20 */
        PAID,
        /** 核销成功：订单 20 → 60，行不存在时用核销快照补 */
        VERIFIED,
        /** 用户申请退款：订单 20 → 70 */
        REFUND_APPLIED,
        /** 退款结算成功：订单 → 80（系统退款只刷新退款字段） */
        REFUND_SETTLED,
        /** 运营人工处理「需人工」退款单：refund_status → 5 */
        REFUND_MANUAL_DONE
    }

    public static MerchantOrderEvent paid(Order order) {
        return new MerchantOrderEvent(order.getOrderNo(), order, null, Type.PAID);
    }

    public static MerchantOrderEvent verified(Order order) {
        return new MerchantOrderEvent(order.getOrderNo(), order, null, Type.VERIFIED);
    }

    public static MerchantOrderEvent refundApplied(Order order, RefundSnapshot refund) {
        return new MerchantOrderEvent(order.getOrderNo(), order, refund, Type.REFUND_APPLIED);
    }

    /**
     * 用户退款结算时 order 非空；系统退款（关单到账/重复支付）没有状态变更，
     * order 传 null，监听器只刷新退款字段。
     */
    public static MerchantOrderEvent refundSettled(Order order, RefundSnapshot refund) {
        return new MerchantOrderEvent(refund.orderNo(), order, refund, Type.REFUND_SETTLED);
    }

    public static MerchantOrderEvent refundManualDone(String orderNo) {
        return new MerchantOrderEvent(orderNo, null, null, Type.REFUND_MANUAL_DONE);
    }
}
