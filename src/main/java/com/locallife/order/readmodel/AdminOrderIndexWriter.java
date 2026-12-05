package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import com.locallife.order.event.AdminOrderEvent;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.payment.entity.PaymentRefund;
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
public class AdminOrderIndexWriter {

    private final AdminOrderIndexMapper mapper;

    public void apply(AdminOrderEvent event) {
        switch (event.type()) {
            case CREATED -> mapper.upsert(fromOrder(event.order(), Order.WAIT_PAY));
            case CLOSED -> mapper.upsert(fromClosed(event.order()));
        }
    }

    public void apply(MerchantOrderEvent event) {
        switch (event.type()) {
            case PAID -> mapper.upsert(fromOrder(event.order(), Order.PAID));
            case VERIFIED -> mapper.upsert(fromOrder(event.order(), Order.VERIFIED));
            case REFUND_APPLIED -> mapper.upsert(fromRefund(event.order(), Order.REFUNDING, event.refund()));
            case REFUND_SETTLED -> {
                if (event.order() != null) {
                    mapper.upsert(fromRefund(event.order(), Order.REFUNDED, event.refund()));
                } else {
                    // 系统退款（关单到账/重复支付）不改变订单状态，只刷新退款字段；
                    // 和商家读模型一致：只有 70 退款中才顺带推进到 80。
                    PaymentRefund refund = Objects.requireNonNull(event.refund(),
                            "系统退款事件缺少退款单");
                    mapper.markRefundSettled(event.orderNo(), refund.getStatus(), refund.getReason(),
                            refund.getRefundedAt());
                }
            }
            case REFUND_MANUAL_DONE -> mapper.markRefundManualDone(event.orderNo());
        }
    }

    private AdminOrderIndex fromOrder(Order order, int orderStatus) {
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
        AdminOrderIndex row = new AdminOrderIndex();
        row.setOrderNo(order.getOrderNo());
        row.setUserId(order.getUserId());
        row.setMerchantId(order.getMerchantId());
        row.setProductTitle(order.getProductTitle());
        row.setQuantity(order.getQuantity());
        row.setPayAmount(order.getPayAmount());
        row.setItemsJson(order.getItemsJson());
        row.setCreatedAt(order.getCreatedAt());
        row.setPaidAt(order.getPaidAt());
        row.setVerifiedAt(order.getVerifiedAt());
        row.setClosedAt(order.getClosedAt());
        return row;
    }

    private AdminOrderIndex fromRefund(Order order, int orderStatus, PaymentRefund refund) {
        AdminOrderIndex row = fromOrder(order, orderStatus);
        Objects.requireNonNull(refund, "管理端订单索引退款事件缺少退款单");
        row.setRefundStatus(refund.getStatus());
        row.setRefundReason(refund.getReason());
        row.setRefundedAt(refund.getRefundedAt());
        return row;
    }
}
