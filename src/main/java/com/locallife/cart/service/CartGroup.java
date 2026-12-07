package com.locallife.cart.service;

import java.math.BigDecimal;
import java.util.List;

/** 一个商家的购物车分组；商家不存在时 merchantName/openStatus 为 null。 */
public record CartGroup(
        Long merchantId,
        String merchantName,
        Integer openStatus,
        List<CartRow> items,
        int totalQuantity,
        BigDecimal totalAmount) {
}
