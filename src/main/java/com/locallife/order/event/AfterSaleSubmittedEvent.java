package com.locallife.order.event;

/**
 * 用户退款申请提交成功后的事件：事务提交后把用户填写的原因写进默认库的 {@code order_after_sale}。
 * <p>
 * 和 {@link MerchantOrderEvent} 一样只带快照字段、不带 Mapper：监听器在事务提交后执行，
 * 不能假设原实体还 attach 在会话上。
 * <p>
 * 事件只在**新创建**退款单时发布；已在退款中/已退款订单的幂等回放不会重复发布，
 * 因此正常一次申请只会写一行。写失败由监听器吞掉并记日志，不影响退款主流程。
 */
public record AfterSaleSubmittedEvent(
        String orderNo,
        Long userId,
        Long merchantId,
        Long refundId,
        String reasonCode,
        String reasonText) {
}
