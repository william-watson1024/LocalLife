package com.locallife.cart.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.cart.entity.CartItem;
import com.locallife.cart.mapper.CartItemMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 购物车查询：我的购物车（按商家分组展示）与角标件数。
 * <p>
 * 所有方法第一参数都是 {@code userId}，只允许 Controller 从 {@code UserContext.userId()} 取，
 * 不接受前端传 user_id。购物车只存 product_id + quantity，价格/标题/库存读时回查商品，
 * 商品被删除或下架时行仍返回并标记 status，用户才有机会删掉它。
 * <p>
 * 写入口（加购/改数量/删除/清空）在 {@link CartService}；视图组装在 {@link CartViewAssembler}。
 */
@Service
@RequiredArgsConstructor
public class CartReadService {

    private final CartItemMapper cartItemMapper;
    private final ProductMapper productMapper;
    private final MerchantMapper merchantMapper;

    /**
     * 我的购物车：按商家分组，组内按加购时间倒序。
     * <p>
     * 商品与商家各一次批量查询，不按行循环查库；商家/商品被删时对应字段留 null，
     * 行本身仍返回，前端提示「已下架」并允许删除。
     */
    public CartView list(Long userId) {
        List<CartItem> rows = cartItemMapper.selectList(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, userId)
                .orderByDesc(CartItem::getCreatedAt)
                .orderByDesc(CartItem::getId));
        if (rows.isEmpty()) {
            return new CartView(List.of(), 0);
        }
        return CartViewAssembler.view(rows, loadProducts(rows), loadMerchants(rows));
    }

    private Map<Long, Product> loadProducts(List<CartItem> rows) {
        Set<Long> ids = new HashSet<>();
        for (CartItem row : rows) {
            ids.add(row.getProductId());
        }
        Map<Long, Product> out = new HashMap<>();
        for (Product product : productMapper.selectByIds(ids)) {
            out.put(product.getId(), product);
        }
        return out;
    }

    private Map<Long, Merchant> loadMerchants(List<CartItem> rows) {
        Set<Long> ids = new HashSet<>();
        for (CartItem row : rows) {
            ids.add(row.getMerchantId());
        }
        Map<Long, Merchant> out = new HashMap<>();
        for (Merchant merchant : merchantMapper.selectByIds(ids)) {
            out.put(merchant.getId(), merchant);
        }
        return out;
    }
}
