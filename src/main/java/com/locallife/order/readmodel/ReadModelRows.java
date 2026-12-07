package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderVerification;
import org.springframework.beans.BeanUtils;

/**
 * 订单/核销快照 → 读模型行的公共列投影。
 * <p>
 * 两个订单读模型（{@link AdminOrderIndex} / {@link MerchantOrder}）从订单快照复制的展示列完全一致，
 * 差别只在各自的订单状态列和金额列，由 writer 在投影后补写；这里只负责「同名列照抄」，
 * 不再手写一长串 setter。
 * <p>
 * 订单视图上的退款三列（{@code refundStatus}/{@code refundReason}/{@code refundedAt}）来自
 * {@code payment_refund}，由 writer 的退款分支单独写，不能从订单快照带进来；
 * {@code updatedAt} 由写入 SQL 刷新，也不复制。核销快照与核销读模型是同名列的全集，无需排除。
 */
final class ReadModelRows {

    private static final String[] ORDER_VIEW_ONLY_COLUMNS = {
            "refundStatus", "refundReason", "refundedAt", "updatedAt"};

    private ReadModelRows() {
    }

    static AdminOrderIndex adminOrder(Order order) {
        return copyColumns(order, new AdminOrderIndex());
    }

    static MerchantOrder merchantOrder(Order order) {
        return copyColumns(order, new MerchantOrder());
    }

    static MerchantVerification verification(OrderVerification record) {
        MerchantVerification row = new MerchantVerification();
        BeanUtils.copyProperties(record, row);
        return row;
    }

    private static <R> R copyColumns(Order order, R row) {
        BeanUtils.copyProperties(order, row, ORDER_VIEW_ONLY_COLUMNS);
        return row;
    }
}
