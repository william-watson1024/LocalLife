package com.locallife.common.payment;

import java.time.LocalDateTime;

/**
 * 支付/退款需要的订单操作端口。
 * <p>
 * payment 只依赖本接口和快照；实现由 order 提供，订单行锁、状态机、库存/券回补和
 * {@code MerchantOrderEvent} 都留在 order 侧，payment 不再 import order 的实体/Mapper/Service。
 * <p>
 * 这些方法都在支付/退款事务内同步调用，和原来的直接调用是同一个事务边界，没有改成异步事件；
 * 事件仍由 order 实现发布给读模型/通知。
 */
public interface OrderPaymentPort {

    /** 发起支付：按用户 + 订单号查，不存在/不属于该用户返回 null。 */
    OrderSnapshot findForPay(Long userId, String orderNo);

    /** 回调：按订单号加锁读订单（内部先用订单索引换分片键），不存在返回 null。 */
    OrderSnapshot lockForPayment(String orderNo);

    /**
     * 10 待支付 → 20 已支付：预占券码、条件更新、券转已使用、发布支付事件。
     * 条件更新 0 行（已取消/超时/已支付）时返回 {@code paid=false} 和最新快照；
     * 若二次读取也拿不到订单，{@code current} 为 null，由 payment 决定退款原因。
     */
    PaidResult markPaid(OrderSnapshot order, LocalDateTime paidAt);

    /** 退款申请：按用户 + 订单号锁订单行，不存在返回 null。 */
    OrderSnapshot lockUserOrder(Long userId, String orderNo);

    /** 20 已支付 → 70 退款中；返回 false 表示状态被并发改过。 */
    boolean markRefunding(OrderSnapshot order);

    /** 退款申请成功后发布订单读模型事件和售后原因事件。 */
    void publishRefundApplied(OrderSnapshot order, RefundSnapshot refund,
                              String reasonCode, String reasonText);

    /** 退款结算/人工退款：按订单号加锁读订单，不存在返回 null。 */
    OrderSnapshot lockForSettlement(String orderNo);

    /** 用户退款结算：70 退款中 → 80 已退款，回补库存/券，发布退款结算事件。 */
    void settleUserRefund(RefundSnapshot refund, String inventoryReason);

    /** 系统退款（关单到账/重复支付）或人工系统退款：只发布退款字段事件，不碰订单状态。 */
    void publishRefundSettled(String orderNo, RefundSnapshot refund);

    record PaidResult(boolean paid, OrderSnapshot current) {}
}
