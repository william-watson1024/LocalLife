package com.locallife.favorite.service;

import com.locallife.favorite.entity.UserFavorite;
import com.locallife.merchant.entity.Merchant;
import com.locallife.product.entity.Product;

import java.util.Map;

/**
 * 收藏行映射：按收藏类型还原成商家行或套餐行。
 * <p>
 * 纯函数，不查库；未知类型（历史脏数据）返回 null，与原来一致。
 */
final class FavoriteRowAssembler {

    private FavoriteRowAssembler() {
    }

    static FavoriteRow toRow(UserFavorite favorite, Map<Long, Product> products,
                             Map<Long, Merchant> merchants) {
        if (UserFavorite.TARGET_MERCHANT.equals(favorite.getTargetType())) {
            return toMerchantRow(favorite, merchants.get(favorite.getTargetId()));
        }
        if (UserFavorite.TARGET_PRODUCT.equals(favorite.getTargetType())) {
            Product product = products.get(favorite.getTargetId());
            Merchant merchant = product == null ? null : merchants.get(product.getMerchantId());
            return toProductRow(favorite, product, merchant);
        }
        return null;
    }

    private static MerchantFavoriteRow toMerchantRow(UserFavorite favorite, Merchant merchant) {
        return new MerchantFavoriteRow(
                favorite.getId(),
                favorite.getTargetType(),
                favorite.getTargetId(),
                merchant == null ? null : merchant.getName(),
                merchant == null ? null : merchant.getCategory(),
                merchant == null ? null : merchant.getRating(),
                merchant == null ? null : merchant.getAddress(),
                merchant == null ? null : merchant.getOpenStatus());
    }

    private static ProductFavoriteRow toProductRow(UserFavorite favorite, Product product, Merchant merchant) {
        return new ProductFavoriteRow(
                favorite.getId(),
                favorite.getTargetType(),
                favorite.getTargetId(),
                product == null ? null : product.getTitle(),
                product == null ? null : product.getSalePrice(),
                product == null ? null : product.getMerchantId(),
                merchant == null ? null : merchant.getName(),
                product == null ? null : product.getStatus());
    }
}
