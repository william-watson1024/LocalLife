package com.locallife.order.service;

/**
 * 单菜品下单的入口参数。
 * <p>
 * 把原来 6 个散参数收成一个强类型对象：后三个字段（幂等键、金额快照）是「同一份用户确认」
 * 的上下文，放在一起后调用方传错位置会直接编译失败。{@code expected} 非空时，
 * Service 会在扣库存/锁券的事务里校验用户确认的金额。
 */
public record OrderCreateCommand(
        Long userId,
        Long productId,
        Integer quantity,
        Long userCouponId,
        String requestId,
        OrderService.AmountSnapshot expected) {}
