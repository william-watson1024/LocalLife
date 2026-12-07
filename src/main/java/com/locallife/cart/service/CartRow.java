package com.locallife.cart.service;

import java.math.BigDecimal;

/** 购物车展示行。商品不存在时 productTitle/price/stock 为 null，status=0。 */
public record CartRow(
        Long cartItemId,
        Long productId,
        String productTitle,
        BigDecimal price,
        Integer quantity,
        BigDecimal amount,
        Integer stock,
        Integer status) {
}
