package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.product.entity.Product;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 我的收藏列表的单元测试：分页、批量回填、行映射与「目标已删除」的降级。
 * <p>
 * 列表先分页收藏、再批量回填（最多三次查询），不能按行循环查库；
 * 目标被删除时行仍要返回、字段留 null，前端才能显示「已下架/不存在」并允许取消收藏。
 */
class FavoriteQueryServiceTest {

    private static final long USER_ID = 7L;
    private static final long MERCHANT_ID = 10L;
    private static final long PRODUCT_ID = 20L;
    private static final long PRODUCT_MERCHANT_ID = 11L;

    private UserFavoriteMapper favoriteMapper;
    private FavoriteTargetLoader targetLoader;
    private FavoriteQueryService service;

    @BeforeAll
    static void initUserFavoriteTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                UserFavorite.class);
    }

    @BeforeEach
    void setUp() {
        favoriteMapper = mock(UserFavoriteMapper.class);
        targetLoader = mock(FavoriteTargetLoader.class);
        service = new FavoriteQueryService(favoriteMapper, targetLoader);
    }

    @Test
    @DisplayName("L-1 商家行 + 套餐行：分别回填，套餐行也带所属商家名")
    void listAssemblesMerchantAndProductRows() {
        UserFavorite merchantFavorite = favorite(1L, UserFavorite.TARGET_MERCHANT, MERCHANT_ID);
        UserFavorite productFavorite = favorite(2L, UserFavorite.TARGET_PRODUCT, PRODUCT_ID);
        stubPage(pageOf(1, 20, 2, List.of(merchantFavorite, productFavorite)));

        Product product = product(PRODUCT_ID, PRODUCT_MERCHANT_ID, "双人套餐");
        Merchant merchant = merchant(MERCHANT_ID, "蜀九香");
        Merchant productMerchant = merchant(PRODUCT_MERCHANT_ID, "鮨心屋");
        when(targetLoader.products(Set.of(PRODUCT_ID))).thenReturn(Map.of(PRODUCT_ID, product));
        when(targetLoader.merchantsFor(Set.of(MERCHANT_ID), Map.of(PRODUCT_ID, product)))
                .thenReturn(Map.of(MERCHANT_ID, merchant, PRODUCT_MERCHANT_ID, productMerchant));

        PageResult<FavoriteRow> result = service.list(USER_ID, null, pageQuery("1", "20"));

        assertEquals(2, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(2, result.records().size());

        MerchantFavoriteRow merchantRow = assertInstanceOf(MerchantFavoriteRow.class, result.records().get(0));
        assertEquals(Long.valueOf(1L), merchantRow.favoriteId());
        assertEquals(UserFavorite.TARGET_MERCHANT, merchantRow.targetType());
        assertEquals(Long.valueOf(MERCHANT_ID), merchantRow.targetId());
        assertEquals("蜀九香", merchantRow.merchantName());
        assertEquals("火锅", merchantRow.category());
        assertEquals(new BigDecimal("4.8"), merchantRow.rating());
        assertEquals("国贸", merchantRow.address());
        assertEquals(Integer.valueOf(1), merchantRow.openStatus());

        ProductFavoriteRow productRow = assertInstanceOf(ProductFavoriteRow.class, result.records().get(1));
        assertEquals(Long.valueOf(2L), productRow.favoriteId());
        assertEquals("双人套餐", productRow.productTitle());
        assertEquals(new BigDecimal("128.00"), productRow.price());
        assertEquals(Long.valueOf(PRODUCT_MERCHANT_ID), productRow.merchantId());
        assertEquals("鮨心屋", productRow.merchantName());
        assertEquals(Integer.valueOf(1), productRow.productStatus());
    }

    @Test
    @DisplayName("L-2 指定 targetType：wrapper 绑定 trim 后的类型，只回填套餐 id")
    void listFiltersByTargetType() {
        stubPage(pageOf(1, 20, 1, List.of(favorite(2L, UserFavorite.TARGET_PRODUCT, PRODUCT_ID))));
        when(targetLoader.products(Set.of(PRODUCT_ID))).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(), Map.of())).thenReturn(Map.of());

        service.list(USER_ID, " PRODUCT ", pageQuery("1", "20"));

        AbstractWrapper<UserFavorite, ?, ?> wrapper = captureListWrapper();
        assertEquals(2, paramsOf(wrapper).size());
        assertTrue(paramsOf(wrapper).values().contains(USER_ID), () -> "缺少 user_id 绑定值");
        assertTrue(paramsOf(wrapper).values().contains(UserFavorite.TARGET_PRODUCT),
                () -> "缺少 target_type 绑定值");
        verify(targetLoader).products(Set.of(PRODUCT_ID));
    }

    @Test
    @DisplayName("L-3 非法 targetType：400，不查库")
    void listRejectsIllegalType() {
        assertBizError(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT",
                () -> service.list(USER_ID, "SHOP", pageQuery("1", "20")));
        verify(favoriteMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-4 历史脏数据（未知类型）：该行跳过，分页 total 不变")
    void listSkipsUnknownTargetType() {
        UserFavorite merchantFavorite = favorite(1L, UserFavorite.TARGET_MERCHANT, MERCHANT_ID);
        UserFavorite dirtyFavorite = favorite(2L, "SHOP", 99L);
        stubPage(pageOf(1, 20, 5, List.of(merchantFavorite, dirtyFavorite)));
        when(targetLoader.products(Set.of())).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(MERCHANT_ID), Map.of()))
                .thenReturn(Map.of(MERCHANT_ID, merchant(MERCHANT_ID, "蜀九香")));

        PageResult<FavoriteRow> result = service.list(USER_ID, null, pageQuery("1", "20"));

        assertEquals(1, result.records().size());
        assertEquals(5, result.total());
        MerchantFavoriteRow row = assertInstanceOf(MerchantFavoriteRow.class, result.records().get(0));
        assertEquals(UserFavorite.TARGET_MERCHANT, row.targetType());
    }

    @Test
    @DisplayName("L-5 商家已删除：行保留，业务字段全 null")
    void listKeepsRowWhenMerchantDeleted() {
        stubPage(pageOf(1, 20, 1, List.of(favorite(1L, UserFavorite.TARGET_MERCHANT, MERCHANT_ID))));
        when(targetLoader.products(Set.of())).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(MERCHANT_ID), Map.of())).thenReturn(Map.of());

        PageResult<FavoriteRow> result = service.list(USER_ID, null, pageQuery("1", "20"));

        assertEquals(1, result.records().size());
        MerchantFavoriteRow row = assertInstanceOf(MerchantFavoriteRow.class, result.records().get(0));
        assertEquals(Long.valueOf(MERCHANT_ID), row.targetId());
        assertNull(row.merchantName());
        assertNull(row.category());
        assertNull(row.rating());
        assertNull(row.address());
        assertNull(row.openStatus());
    }

    @Test
    @DisplayName("L-6 套餐已删除：行保留，商品字段与商家名全 null")
    void listKeepsRowWhenProductDeleted() {
        stubPage(pageOf(1, 20, 1, List.of(favorite(2L, UserFavorite.TARGET_PRODUCT, PRODUCT_ID))));
        when(targetLoader.products(Set.of(PRODUCT_ID))).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(), Map.of())).thenReturn(Map.of());

        PageResult<FavoriteRow> result = service.list(USER_ID, null, pageQuery("1", "20"));

        ProductFavoriteRow row = assertInstanceOf(ProductFavoriteRow.class, result.records().get(0));
        assertEquals(Long.valueOf(PRODUCT_ID), row.targetId());
        assertNull(row.productTitle());
        assertNull(row.price());
        assertNull(row.merchantId());
        assertNull(row.merchantName());
        assertNull(row.productStatus());
    }

    @Test
    @DisplayName("L-7 排序：created_at DESC, id DESC（同秒收藏靠 id 做 tie-breaker）")
    void listOrdersByCreatedAtThenId() {
        stubPage(pageOf(1, 20, 0, List.of()));
        when(targetLoader.products(Set.of())).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(), Map.of())).thenReturn(Map.of());

        service.list(USER_ID, null, pageQuery("1", "20"));

        String where = captureListWrapper().getSqlSegment();
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
    }

    @Test
    @DisplayName("L-8 分页参数钳制：page=0 按 1、size=999 按 100")
    void listClampsPageQuery() {
        stubPage(pageOf(1, 100, 0, List.of()));
        when(targetLoader.products(Set.of())).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(), Map.of())).thenReturn(Map.of());

        PageResult<FavoriteRow> result = service.list(USER_ID, null, pageQuery("0", "999"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(favoriteMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
        assertEquals(1, result.page());
        assertEquals(100, result.size());
    }

    @Test
    @DisplayName("L-9 空页：返回空列表，回填收到空集合而不是跳过")
    void listHandlesEmptyPage() {
        stubPage(pageOf(1, 20, 0, List.of()));
        when(targetLoader.products(Set.of())).thenReturn(Map.of());
        when(targetLoader.merchantsFor(Set.of(), Map.of())).thenReturn(Map.of());

        PageResult<FavoriteRow> result = service.list(USER_ID, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        verify(targetLoader).products(Set.of());
        verify(targetLoader).merchantsFor(Set.of(), Map.of());
    }

    // ---------------------------------------------------------------- helpers

    private void stubPage(Page<UserFavorite> page) {
        when(favoriteMapper.selectPage(any(), any())).thenReturn(page);
    }

    private AbstractWrapper<UserFavorite, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<UserFavorite>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(favoriteMapper, times(1)).selectPage(any(), captor.capture());
        return (AbstractWrapper<UserFavorite, ?, ?>) captor.getValue();
    }

    private static void assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
    }

    private static Map<String, Object> paramsOf(AbstractWrapper<UserFavorite, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "列表查询必须带 ORDER BY：" + where);
        return Arrays.stream(where.substring(orderByIndex + "ORDER BY".length()).split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<UserFavorite> pageOf(long current, long size, long total, List<UserFavorite> records) {
        Page<UserFavorite> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static UserFavorite favorite(long id, String targetType, long targetId) {
        UserFavorite favorite = new UserFavorite();
        favorite.setId(id);
        favorite.setUserId(USER_ID);
        favorite.setTargetType(targetType);
        favorite.setTargetId(targetId);
        return favorite;
    }

    private static Merchant merchant(long id, String name) {
        Merchant merchant = new Merchant();
        merchant.setId(id);
        merchant.setName(name);
        merchant.setCategory("火锅");
        merchant.setRating(new BigDecimal("4.8"));
        merchant.setAddress("国贸");
        merchant.setOpenStatus(1);
        return merchant;
    }

    private static Product product(long id, long merchantId, String title) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(merchantId);
        product.setTitle(title);
        product.setSalePrice(new BigDecimal("128.00"));
        product.setStatus(1);
        return product;
    }
}
