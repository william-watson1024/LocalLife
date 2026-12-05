package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.payment.entity.PaymentRefund;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 把商家订单事件写进读模型。不吞异常——由调用方决定写失败之后怎么办：
 * 请求链路里的监听器只记日志，补偿任务则整轮失败、下轮重试。
 * <p>
 * 所有入口最终都走 {@link MerchantOrderMapper#upsert(MerchantOrder)}：主键是 order_no，
 * 重复支付回调、重复核销、重复补偿都只会覆盖同一行。
 */
@Component
@RequiredArgsConstructor
public class MerchantOrderWriter {

    private final MerchantOrderMapper mapper;

    public void apply(MerchantOrderEvent event) {
        switch (event.type()) {
            case PAID -> mapper.upsert(fromOrder(event.order(), Order.PAID));
            case VERIFIED -> mapper.upsert(fromOrder(event.order(), Order.VERIFIED));
            case REFUND_APPLIED -> mapper.upsert(fromRefund(event.order(), Order.REFUNDING, event.refund()));
            case REFUND_SETTLED -> {
                if (event.order() != null) {
                    mapper.upsert(fromRefund(event.order(), Order.REFUNDED, event.refund()));
                } else {
                    // 系统退款（关单到账/重复支付）不改变原订单状态，只刷新退款字段
                    PaymentRefund refund = Objects.requireNonNull(event.refund(), "系统退款事件缺少退款单");
                    mapper.markRefundSettled(event.orderNo(), refund.getStatus(), refund.getReason(),
                            refund.getRefundedAt());
                }
            }
            case REFUND_MANUAL_DONE -> mapper.markRefundManualDone(event.orderNo());
        }
    }

    /**
     * 核销补偿：只有核销快照，没有订单金额/用户信息。
     * 这些列允许为空，upsert 时 NULL 不会覆盖已有的完整数据。
     */
    public void applyVerifiedSnapshot(MerchantOrder row) {
        row.setOrderStatus(Order.VERIFIED);
        mapper.upsert(row);
    }

    private MerchantOrder fromOrder(Order order, int orderStatus) {
        Objects.requireNonNull(order, "商家订单事件缺少订单");
        MerchantOrder row = new MerchantOrder();
        row.setOrderNo(order.getOrderNo());
        row.setMerchantId(order.getMerchantId());
        row.setUserId(order.getUserId());
        row.setProductTitle(order.getProductTitle());
        row.setQuantity(order.getQuantity());
        row.setItemsJson(order.getItemsJson());
        row.setOriginalAmount(order.getOriginalAmount());
        row.setDiscountAmount(order.getDiscountAmount());
        row.setPayAmount(order.getPayAmount());
        row.setOrderStatus(orderStatus);
        row.setCreatedAt(order.getCreatedAt());
        row.setPaidAt(order.getPaidAt());
        row.setVerifiedAt(order.getVerifiedAt());
        return row;
    }

    private MerchantOrder fromRefund(Order order, int orderStatus, PaymentRefund refund) {
        MerchantOrder row = fromOrder(order, orderStatus);
        Objects.requireNonNull(refund, "商家订单退款事件缺少退款单");
        row.setRefundStatus(refund.getStatus());
        row.setRefundReason(refund.getReason());
        row.setRefundedAt(refund.getRefundedAt());
        return row;
    }
}
