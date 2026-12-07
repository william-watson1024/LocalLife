package com.locallife.order.support;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.PaymentRefundQuery;
import com.locallife.order.entity.Order;

import java.util.Set;

/**
 * 订单/退款状态筛选项的取值范围校验，平台订单列表与商家订单列表共用。
 * <p>
 * 状态值来自 {@link Order} / {@link PaymentRefundQuery} 常量；传 null 表示不筛，不做校验。
 * 非法值直接按参数错误返回，避免拼进查询后静默查出空列表。
 */
public final class OrderQueryStatuses {

    private static final Set<Integer> ORDER_STATUSES = Set.of(
            Order.WAIT_PAY, Order.PAID, Order.CANCELLED, Order.TIMEOUT_CLOSED,
            Order.ABNORMAL, Order.VERIFIED, Order.REFUNDING, Order.REFUNDED);
    private static final Set<Integer> REFUND_STATUSES = Set.of(
            PaymentRefundQuery.WAIT, PaymentRefundQuery.DONE, PaymentRefundQuery.FAILED,
            PaymentRefundQuery.PROCESSING, PaymentRefundQuery.MANUAL, PaymentRefundQuery.MANUAL_DONE);

    private OrderQueryStatuses() {}

    public static void requireOrderStatus(Integer status) {
        if (status != null && !ORDER_STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单状态不正确");
        }
    }

    public static void requireRefundStatus(Integer refundStatus) {
        if (refundStatus != null && !REFUND_STATUSES.contains(refundStatus)) {
            throw new BizException(ResultCode.PARAM_ERROR, "退款状态不正确");
        }
    }
}
