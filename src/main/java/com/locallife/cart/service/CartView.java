package com.locallife.cart.service;

import java.util.List;

/** 整个购物车；totalQuantity 是所有商品件数之和，用于顶部/角标。 */
public record CartView(List<CartGroup> groups, int totalQuantity) {
}
