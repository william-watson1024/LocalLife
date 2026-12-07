package com.locallife.order.service;

import java.util.List;

/**
 * 购物车下单的入口参数。
 * <p>
 * 与单菜品 {@link OrderCreateCommand} 的差异只有「商家 + 多行商品」；幂等键与金额快照的语义完全一致。
 * lines 的数量上限、商品是否同属该商家由 {@link OrderPricingService} 校验。
 */
public record CartCreateCommand(
        Long userId,
        Long merchantId,
        List<OrderService.CartLine> items,
        Long userCouponId,
        String requestId,
        OrderService.AmountSnapshot expected) {}
