package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import com.locallife.order.event.AdminOrderEvent;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.service.PaymentRefundQuery.RefundSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 把订单事件写进管理端全状态索引。不吞异常——由调用方决定写失败之后怎么办：
 * 请求链路里的监听器只记日志，不阻塞支付/核销/退款主流程。
 * <p>
 * 所有入口最终都走 {@link AdminOrderIndexMapper#upsert(AdminOrderIndex)}：主键是 order_no，
 * 重复支付回调、重复核销、重复退款事件都只会覆盖同一行。
 * <p>
 * 事件来源分两类：
 * <ul>
 *   <li>{@link AdminOrderEvent}：下单成功（10）、取消/超时关单（30/40）；</li>
 *   <li>{@link MerchantOrderEvent}：支付成功（20）、核销（60）、退款申请（70）、退款结算（80）、
 *       人工退款终态（退款状态 5）。这里只读事件快照，不修改商家读模型的任何行为。</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class AdminOrderIndexWriter extends MerchantOrderEventApplier<AdminOrderIndex> {

    private final AdminOrderIndexMapper mapper;

    public void apply(AdminOrderEvent event) {
        switch (event.type()) {
            case CREATED -> mapper.upsert(fromOrder(event.order(), Order.WAIT_PAY));
            case CLOSED -> mapper.upsert(fromClosed(event.order()));
        }
    }

    @Override
    void upsert(AdminOrderIndex row) {
        mapper.upsert(row);
    }

    @Override
    void markRefundSettled(String orderNo, RefundSnapshot refund) {
        mapper.markRefundSettled(orderNo, refund.status(), refund.reason(), refund.refundedAt());
    }

    @Override
    void markRefundManualDone(String orderNo) {
        mapper.markRefundManualDone(orderNo);
    }

    @Override
    AdminOrderIndex fromOrder(Order order, int orderStatus) {
        AdminOrderIndex row = base(order);
        row.setOrderStatus(orderStatus);
        return row;
    }

    /** 关单事件只接受取消/超时两种终态，状态取关单后的订单快照。 */
    private AdminOrderIndex fromClosed(Order order) {
        AdminOrderIndex row = base(order);
        Integer status = order.getStatus();
        if (status == null || (status != Order.CANCELLED && status != Order.TIMEOUT_CLOSED)) {
            throw new IllegalArgumentException("关单事件订单状态不合法 orderNo="
                    + order.getOrderNo() + " status=" + status);
        }
        row.setOrderStatus(status);
        row.setClosedAt(order.getClosedAt());
        return row;
    }

    /**
     * 事件快照 → 索引行。可空列统一填快照值，由写入 SQL 的 COALESCE 决定「NULL 不覆盖已有值」。
     */
    private AdminOrderIndex base(Order order) {
        Objects.requireNonNull(order, "管理端订单索引事件缺少订单");
        return ReadModelRows.adminOrder(order);
    }

    @Override
    AdminOrderIndex fromRefund(Order order, int orderStatus, RefundSnapshot refund) {
        AdminOrderIndex row = fromOrder(order, orderStatus);
        Objects.requireNonNull(refund, "管理端订单索引退款事件缺少退款单");
        row.setRefundStatus(refund.status());
        row.setRefundReason(refund.reason());
        row.setRefundedAt(refund.refundedAt());
        return row;
    }
}
