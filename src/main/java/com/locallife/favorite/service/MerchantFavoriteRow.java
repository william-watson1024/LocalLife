package com.locallife.favorite.service;

import java.math.BigDecimal;

/** 商家收藏行。商家被删时除 id 外的业务字段全为 null。 */
public record MerchantFavoriteRow(
        Long favoriteId,
        String targetType,
        Long targetId,
        String merchantName,
        String category,
        BigDecimal rating,
        String address,
        Integer openStatus) implements FavoriteRow {
}
