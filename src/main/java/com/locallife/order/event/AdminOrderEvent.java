package com.locallife.order.event;

import com.locallife.order.entity.Order;

/**
 * 管理端全状态订单索引的写入事件：只补 {@link MerchantOrderEvent} 覆盖不到的两个点。
 * <p>
 * 支付、核销、退款继续复用 {@link MerchantOrderEvent}——那些事件已经带了完整的订单/退款快照，
 * 管理端索引监听器与商家读模型监听器一样，在事务提交后按 order_no 幂等 upsert。
 * 只有「下单落库（待支付）」和「取消/超时关单」没有对应事件，所以单独发这一条。
 * <p>
 * 和 {@code MerchantOrderEvent} 一样只带快照、不带 Mapper：监听器在事务提交后执行，
 * 不能假设原实体还 attach 在会话上。关单事件的 {@code order} 必须是关单后的快照
 * （status=30/40、closedAt 已填），由 {@code OrderService#close} 负责。
 */
public record AdminOrderEvent(String orderNo, Order order, Type type) {

    public enum Type {
        /** 下单成功：索引新增一行待支付订单（10） */
        CREATED,
        /** 取消/超时关单：状态推到 30/40 并写 closed_at，只覆盖仍为 10 的行 */
        CLOSED
    }

    public static AdminOrderEvent created(Order order) {
        return new AdminOrderEvent(order.getOrderNo(), order, Type.CREATED);
    }

    public static AdminOrderEvent closed(Order order) {
        return new AdminOrderEvent(order.getOrderNo(), order, Type.CLOSED);
    }
}
