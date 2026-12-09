package com.locallife.favorite.service;

import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 收藏目标批量回填的单元测试。
 * <p>
 * 一页收藏可能同时有商家和套餐，回填必须合并成最多三次批量查询：空集合直接短路、
 * 套餐所属商家先去重再查，不按行循环查库。
 */
class FavoriteTargetLoaderTest {

    private MerchantMapper merchantMapper;
    private ProductMapper productMapper;
    private FavoriteTargetLoader loader;

    @BeforeEach
    void setUp() {
        merchantMapper = mock(MerchantMapper.class);
        productMapper = mock(ProductMapper.class);
        loader = new FavoriteTargetLoader(merchantMapper, productMapper);
    }

    @Test
    @DisplayName("B-1 套餐 id 非空：一次 selectByIds，按 id 建索引")
    void productsLoadsInOneQuery() {
        when(productMapper.selectByIds(Set.of(20L, 21L))).thenReturn(List.of(
                product(20L, 11L, "双人套餐"), product(21L, 11L, "单人餐")));

        Map<Long, Product> products = loader.products(Set.of(20L, 21L));

        assertEquals(2, products.size());
        assertEquals("双人套餐", products.get(20L).getTitle());
        assertEquals("单人餐", products.get(21L).getTitle());
        verify(productMapper, times(1)).selectByIds(Set.of(20L, 21L));
    }

    @Test
    @DisplayName("B-2 套餐 id 为空：直接返回空表，不查库")
    void productsSkipsEmptyIds() {
        Map<Long, Product> products = loader.products(Set.of());

        assertTrue(products.isEmpty());
        verifyNoInteractions(productMapper);
    }

    @Test
    @DisplayName("B-3 商家 id 非空：一次 selectByIds，按 id 建索引")
    void merchantsLoadsInOneQuery() {
        when(merchantMapper.selectByIds(Set.of(10L))).thenReturn(List.of(merchant(10L, "蜀九香")));

        Map<Long, Merchant> merchants = loader.merchants(Set.of(10L));

        assertEquals(1, merchants.size());
        assertEquals("蜀九香", merchants.get(10L).getName());
        verify(merchantMapper, times(1)).selectByIds(Set.of(10L));
    }

    @Test
    @DisplayName("B-4 商家 id 为空：直接返回空表，不查库")
    void merchantsSkipsEmptyIds() {
        Map<Long, Merchant> merchants = loader.merchants(Set.of());

        assertTrue(merchants.isEmpty());
        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("B-5 合并回填：商家收藏一次、套餐所属商家一次，两者去重")
    void merchantsForMergesProductMerchants() {
        when(merchantMapper.selectByIds(Set.of(10L))).thenReturn(List.of(merchant(10L, "蜀九香")));
        when(merchantMapper.selectByIds(Set.of(11L))).thenReturn(List.of(merchant(11L, "鮨心屋")));
        Map<Long, Product> products = Map.of(
                20L, product(20L, 11L, "双人套餐"),
                21L, product(21L, 10L, "单人餐"));

        Map<Long, Merchant> merchants = loader.merchantsFor(Set.of(10L), products);

        assertEquals(2, merchants.size());
        assertEquals("蜀九香", merchants.get(10L).getName());
        assertEquals("鮨心屋", merchants.get(11L).getName());
        verify(merchantMapper, times(1)).selectByIds(Set.of(10L));
        verify(merchantMapper, times(1)).selectByIds(Set.of(11L));
        verify(merchantMapper, times(2)).selectByIds(any());
    }

    @Test
    @DisplayName("B-6 套餐商家已在商家收藏里：第二次查询集合为空，不再查库")
    void merchantsForSkipsDuplicateMerchantIds() {
        when(merchantMapper.selectByIds(Set.of(10L))).thenReturn(List.of(merchant(10L, "蜀九香")));
        Map<Long, Product> products = Map.of(21L, product(21L, 10L, "单人餐"));

        Map<Long, Merchant> merchants = loader.merchantsFor(Set.of(10L), products);

        assertEquals(1, merchants.size());
        verify(merchantMapper, times(1)).selectByIds(any());
        verify(merchantMapper, never()).selectByIds(Set.of());
    }

    @Test
    @DisplayName("B-7 套餐没有商家（已删除）：只查商家收藏，不产生空查询")
    void merchantsForIgnoresProductWithoutMerchant() {
        when(merchantMapper.selectByIds(Set.of(10L))).thenReturn(List.of(merchant(10L, "蜀九香")));
        Map<Long, Product> products = Map.of(20L, product(20L, null, "双人套餐"));

        Map<Long, Merchant> merchants = loader.merchantsFor(Set.of(10L), products);

        assertFalse(merchants.isEmpty());
        verify(merchantMapper, times(1)).selectByIds(any());
    }

    private static Merchant merchant(long id, String name) {
        Merchant merchant = new Merchant();
        merchant.setId(id);
        merchant.setName(name);
        return merchant;
    }

    private static Product product(long id, Long merchantId, String title) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(merchantId);
        product.setTitle(title);
        return product;
    }
}
