package com.locallife.favorite.service;

import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 收藏目标的批量回填：一页收藏里可能同时有商家和套餐，最多三次批量查询。
 * <p>
 * 只做「按 id 批量取对象」，不判断收藏行是否可见、也不组装视图；
 * 分页与展示在 {@link FavoriteQueryService}，行映射在 {@link FavoriteRowAssembler}。
 */
@Service
@RequiredArgsConstructor
public class FavoriteTargetLoader {

    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;

    public Map<Long, Product> products(Set<Long> ids) {
        Map<Long, Product> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (Product product : productMapper.selectByIds(ids)) {
            out.put(product.getId(), product);
        }
        return out;
    }

    public Map<Long, Merchant> merchants(Set<Long> ids) {
        Map<Long, Merchant> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (Merchant merchant : merchantMapper.selectByIds(ids)) {
            out.put(merchant.getId(), merchant);
        }
        return out;
    }

    /** 商家收藏的商家 + 套餐所属商家合并成一次批量查询：套餐行也要展示商家名。 */
    public Map<Long, Merchant> merchantsFor(Set<Long> merchantIds, Map<Long, Product> products) {
        Map<Long, Merchant> merchants = merchants(merchantIds);
        Set<Long> productMerchantIds = new HashSet<>();
        for (Product product : products.values()) {
            if (product.getMerchantId() != null) {
                productMerchantIds.add(product.getMerchantId());
            }
        }
        productMerchantIds.removeAll(merchants.keySet());
        merchants.putAll(merchants(productMerchantIds));
        return merchants;
    }
}
