package com.locallife.common.payment;

/**
 * 订单状态常量：payment 只读订单状态，不再 import order 的实体。
 * <p>
 * 数值与 {@code order.entity.Order} 的 WAIT_PAY..REFUNDED 保持一致；Order 侧改为引用本类。
 */
public final class OrderStatuses {
    public static final int WAIT_PAY = 10;
    public static final int PAID = 20;
    public static final int CANCELLED = 30;
    public static final int TIMEOUT_CLOSED = 40;
    public static final int ABNORMAL = 50;
    public static final int VERIFIED = 60;
    public static final int REFUNDING = 70;
    public static final int REFUNDED = 80;

    private OrderStatuses() {}
}
