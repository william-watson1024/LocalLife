package com.locallife.cart.service;

import com.locallife.cart.entity.CartItem;
import com.locallife.merchant.entity.Merchant;
import com.locallife.product.entity.Product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把购物车原始行组装成前端展示结构：按商家分组、算行金额、标记已下架商品。
 * <p>
 * 纯映射，不查库：商品与商家由 {@link CartReadService} 一次批量取好传进来，
 * 所以「怎么拼视图」和「怎么读数据」互不影响。
 */
final class CartViewAssembler {

    private CartViewAssembler() {
    }

    static CartView view(List<CartItem> rows, Map<Long, Product> products, Map<Long, Merchant> merchants) {
        Map<Long, List<CartItem>> byMerchant = groupByMerchant(rows);
        List<CartGroup> groups = new ArrayList<>(byMerchant.size());
        for (Long merchantId : byMerchant.keySet()) {
            groups.add(group(merchantId, byMerchant.get(merchantId), products, merchants));
        }
        return new CartView(groups, totalQuantityOf(rows));
    }

    /** LinkedHashMap 保住「最近加购的商家在前」；groupingBy 默认 HashMap 会打乱顺序。 */
    private static Map<Long, List<CartItem>> groupByMerchant(List<CartItem> rows) {
        Map<Long, List<CartItem>> byMerchant = new LinkedHashMap<>();
        for (CartItem row : rows) {
            byMerchant.computeIfAbsent(row.getMerchantId(), ignored -> new ArrayList<>()).add(row);
        }
        return byMerchant;
    }

    /** 一个商家分组：商品信息来自批量查询，商品被删时对应字段留 null，行本身仍返回。 */
    private static CartGroup group(Long merchantId, List<CartItem> rows,
                                   Map<Long, Product> products, Map<Long, Merchant> merchants) {
        Merchant merchant = merchants.get(merchantId);
        List<CartRow> itemRows = new ArrayList<>(rows.size());
        int groupQuantity = 0;
        BigDecimal groupAmount = BigDecimal.ZERO;
        for (CartItem row : rows) {
            CartRow item = row(row, products.get(row.getProductId()));
            itemRows.add(item);
            groupQuantity += item.quantity();
            if (item.amount() != null) {
                groupAmount = groupAmount.add(item.amount());
            }
        }
        return new CartGroup(
                merchantId,
                merchant == null ? null : merchant.getName(),
                merchant == null ? null : merchant.getOpenStatus(),
                itemRows,
                groupQuantity,
                groupAmount.setScale(2, RoundingMode.HALF_UP));
    }

    private static CartRow row(CartItem row, Product product) {
        int quantity = quantityOf(row);
        BigDecimal price = product == null ? null : product.getSalePrice();
        return new CartRow(
                row.getId(),
                row.getProductId(),
                product == null ? null : product.getTitle(),
                price,
                quantity,
                amountOf(price, quantity),
                product == null ? null : product.getStock(),
                product == null ? 0 : product.getStatus());
    }

    /** 行金额 = 售价 × 数量，保留两位小数；商品被删、售价缺失时整行为 null。 */
    private static BigDecimal amountOf(BigDecimal price, int quantity) {
        return price == null ? null
                : price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
    }

    /** 所有商品的件数之和，用于购物车顶部/角标。 */
    static int totalQuantityOf(List<CartItem> rows) {
        int total = 0;
        for (CartItem row : rows) {
            total += quantityOf(row);
        }
        return total;
    }

    private static int quantityOf(CartItem row) {
        return row.getQuantity() == null ? 0 : row.getQuantity();
    }
}
