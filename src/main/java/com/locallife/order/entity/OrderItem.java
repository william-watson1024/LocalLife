package com.locallife.order.entity;

import java.math.BigDecimal;

/**
 * 订单里的一道菜。
 * <p>
 * 不单独建表：订单明细随订单行保存在 {@code orders.items_json}，读订单时解析成这个 DTO。
 * 金额是下单时的快照，之后商品改名/改价都不影响历史订单。
 * <p>
 * {@code price} 是单价，{@code amount} 是 {@code price × quantity}；
 * 两者都由下单时重新读取的商品售价计算，不信任前端传值。
 */
public record OrderItem(
        Long productId,
        String productTitle,
        BigDecimal price,
        Integer quantity,
        BigDecimal amount) {
}
