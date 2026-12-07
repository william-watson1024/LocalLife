package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.service.PaymentRefundQuery.RefundSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 把商家订单事件写进读模型。不吞异常——由调用方决定写失败之后怎么办：
 * 请求链路里的监听器只记日志，补偿任务则整轮失败、下轮重试。
 * <p>
 * 所有入口最终都走 {@link MerchantOrderMapper#upsert(MerchantOrder)}：主键是 order_no，
 * 重复支付回调、重复核销、重复补偿都只会覆盖同一行。
 * <p>
 * {@link MerchantOrderEvent} 的分发与系统退款兜底在 {@link MerchantOrderEventApplier}，
 * 与管理端索引共用同一套流程；这里只提供行构造和 mapper 写入。
 */
@Component
@RequiredArgsConstructor
public class MerchantOrderWriter extends MerchantOrderEventApplier<MerchantOrder> {

    private final MerchantOrderMapper mapper;

    /**
     * 核销补偿：只有核销快照，没有订单金额/用户信息。
     * 这些列允许为空，upsert 时 NULL 不会覆盖已有的完整数据。
     */
    public void applyVerifiedSnapshot(MerchantOrder row) {
        row.setOrderStatus(Order.VERIFIED);
        mapper.upsert(row);
    }

    @Override
    void upsert(MerchantOrder row) {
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
    MerchantOrder fromOrder(Order order, int orderStatus) {
        Objects.requireNonNull(order, "商家订单事件缺少订单");
        MerchantOrder row = ReadModelRows.merchantOrder(order);
        row.setOrderStatus(orderStatus);
        return row;
    }

    @Override
    MerchantOrder fromRefund(Order order, int orderStatus, RefundSnapshot refund) {
        MerchantOrder row = fromOrder(order, orderStatus);
        Objects.requireNonNull(refund, "商家订单退款事件缺少退款单");
        row.setRefundStatus(refund.status());
        row.setRefundReason(refund.reason());
        row.setRefundedAt(refund.refundedAt());
        return row;
    }
}
