package com.locallife.order.service;

/**
 * 单菜品落单参数，供 {@link OrderService#create} 使用。
 * <p>
 * {@code orderNo} 由调用方提前生成（含逻辑分片号），扣库存和落单用同一个号；
 * {@code requestId} 已经过 canonical 归一化，落库仍由 {@link OrderService} 再兜一次底。
 */
public record PlaceOrderCommand(
        Long userId,
        Long productId,
        Integer quantity,
        Long userCouponId,
        String requestId,
        OrderService.AmountSnapshot expected,
        String orderNo) {}
