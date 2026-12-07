package com.locallife.order.service;

import java.util.List;

/**
 * 购物车落单参数，供 {@link OrderService#createCart} 使用。
 * <p>
 * {@code lines} 是已经归一化的结算行（顺序即用户选择顺序）；{@code orderNo} 与扣库存共用；
 * {@code requestId} 已经过 canonical 归一化。
 */
public record PlaceCartOrderCommand(
        Long userId,
        Long merchantId,
        List<OrderService.CartLine> lines,
        Long userCouponId,
        String requestId,
        OrderService.AmountSnapshot expected,
        String orderNo) {}
