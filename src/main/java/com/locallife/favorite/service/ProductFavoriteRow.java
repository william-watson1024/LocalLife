package com.locallife.favorite.service;

import java.math.BigDecimal;

/** 套餐收藏行。套餐被删时商品字段为 null；商家被删时 merchantName 为 null。 */
public record ProductFavoriteRow(
        Long favoriteId,
        String targetType,
        Long targetId,
        String productTitle,
        BigDecimal price,
        Long merchantId,
        String merchantName,
        Integer productStatus) implements FavoriteRow {
}
