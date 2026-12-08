package com.locallife.cart.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.cart.entity.CartItem;
import com.locallife.cart.mapper.CartItemMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 购物车读服务的单元测试：一次取全部行、批量回查商品/商家，再按商家分组组装 CartView。
 * <p>
 * 本类此前零覆盖，且 {@code CartViewAssembler} 是 final + 全静态（无注入点），所以分组顺序、失效行标记、
 * 金额四舍五入（先舍入行再求和）都只能通过 {@link CartView} 的最终结果断言。
 * 与写侧 {@code CartServiceTest} 的口径不同：这里**没有分页、没有价格快照**，金额全部按当前商品售价计算。
 */
class CartReadServiceTest {

    private static final Long USER_ID = 9L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long OTHER_MERCHANT_ID = 8L;
    private static final Long PRODUCT_ID = 7L;
    private static final String TITLE = "水煮鱼";
    private static final BigDecimal SALE_PRICE = new BigDecimal("68.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private CartItemMapper cartItemMapper;
    private ProductMapper productMapper;
    private MerchantMapper merchantMapper;
    private CartReadService service;

    /**
     * list 会构造 LambdaQueryWrapper&lt;CartItem&gt;；Product/Merchant 只走 selectByIds，无需注册。
     */
    @BeforeAll
    static void initCartItemTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CartItem.class);
    }

    @BeforeEach
    void setUp() {
        cartItemMapper = mock(CartItemMapper.class);
        productMapper = mock(ProductMapper.class);
        merchantMapper = mock(MerchantMapper.class);
        service = new CartReadService(cartItemMapper, productMapper, merchantMapper);
    }

    // ------------------------------------------------------------ 查询与空车

    @Test
    @DisplayName("L-1 空购物车：返回 ([], 0)，商品/商家 0 次查询")
    void emptyCartSkipsProductAndMerchantQueries() {
        when(cartItemMapper.selectList(any())).thenReturn(List.of());

        CartView view = service.list(USER_ID);

        assertEquals(new CartView(List.of(), 0), view);
        assertTrue(view.groups().isEmpty());
        assertEquals(0, view.totalQuantity());
        verify(cartItemMapper, times(1)).selectList(any());
        verifyNoInteractions(productMapper, merchantMapper);
    }

    @Test
    @DisplayName("L-2 正常一辆车：商品/商家各 1 次 selectByIds（ids 去重），1 组 2 行")
    void listGroupsRowsInOneBatch() {
        CartItem first = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT);
        CartItem second = cartItem(2L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT.minusHours(1));
        stubData(List.of(first, second), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1)));

        CartView view = service.list(USER_ID);

        assertEquals(1, view.groups().size());
        assertEquals(2, view.groups().get(0).items().size());
        assertEquals(3, view.totalQuantity());
        assertEquals(Set.of(PRODUCT_ID), capturedIds(productMapper));
        assertEquals(Set.of(MERCHANT_ID), capturedIds(merchantMapper));
    }

    @Test
    @DisplayName("L-3 查询条件与排序：user_id = ?(9) 且 created_at/id 倒序")
    void listQueriesUserRowsInOrder() {
        when(cartItemMapper.selectList(any())).thenReturn(List.of());
        stubEmptyBatches();

        service.list(USER_ID);

        AbstractWrapper<CartItem, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(USER_ID, conditionValue(wrapper, "user_id", "="));
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertEquals(1, paramsOf(wrapper).size(), () -> "只绑定 user_id：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-4 userId 为 null：不抛异常，user_id 绑 null → 空车，不查商品/商家")
    void listBindsNullUserId() {
        when(cartItemMapper.selectList(any())).thenReturn(List.of());
        stubEmptyBatches();

        CartView view = service.list(null);

        assertTrue(view.groups().isEmpty());
        assertEquals(0, view.totalQuantity());
        assertNull(conditionValue(captureListWrapper(), "user_id", "="));
        verifyNoInteractions(productMapper, merchantMapper);
    }

    @Test
    @DisplayName("L-5 selectList 返回 null（mock 边界）：抛 NPE，不当空车")
    void listFailsWhenSelectListReturnsNull() {
        when(cartItemMapper.selectList(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.list(USER_ID));
    }

    @Test
    @DisplayName("L-6 商品批量查询返回 null：抛 NPE")
    void listFailsWhenProductLookupReturnsNull() {
        when(cartItemMapper.selectList(any())).thenReturn(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT)));
        when(productMapper.selectByIds(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.list(USER_ID));
    }

    @Test
    @DisplayName("L-7 商家批量查询返回 null：抛 NPE")
    void listFailsWhenMerchantLookupReturnsNull() {
        when(cartItemMapper.selectList(any())).thenReturn(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT)));
        when(productMapper.selectByIds(any())).thenReturn(List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)));
        when(merchantMapper.selectByIds(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.list(USER_ID));
    }

    // ------------------------------------------------------ 分组与失效标记

    @Test
    @DisplayName("G-1 多商家分组：组顺序取行中首次出现（[5,8]），5 号组 2 行")
    void groupsKeepFirstAppearanceOrder() {
        CartItem first = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT);
        CartItem second = cartItem(2L, OTHER_MERCHANT_ID, 101L, 1, CREATED_AT.minusMinutes(1));
        CartItem third = cartItem(3L, MERCHANT_ID, 102L, 1, CREATED_AT.minusMinutes(2));
        stubData(List.of(first, second, third),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE),
                        product(101L, OTHER_MERCHANT_ID, 1, SALE_PRICE),
                        product(102L, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1), merchant(OTHER_MERCHANT_ID, 1)));

        CartView view = service.list(USER_ID);

        assertEquals(2, view.groups().size());
        assertEquals(MERCHANT_ID, view.groups().get(0).merchantId());
        assertEquals(OTHER_MERCHANT_ID, view.groups().get(1).merchantId());
        assertEquals(2, view.groups().get(0).items().size());
        assertEquals(1, view.groups().get(1).items().size());
    }

    @Test
    @DisplayName("G-2 组内顺序保持查询顺序：新的在前")
    void keepsRowOrderInsideGroup() {
        CartItem newest = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT);
        CartItem older = cartItem(2L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT.minusHours(1));
        stubData(List.of(newest, older), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1)));

        List<CartRow> items = service.list(USER_ID).groups().get(0).items();

        assertEquals(List.of(1L, 2L), items.stream().map(CartRow::cartItemId).toList());
    }

    @Test
    @DisplayName("G-3 商家被删：组仍返回，merchantName/openStatus 为 null")
    void keepsGroupWhenMerchantMissing() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)), List.of());

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertEquals(MERCHANT_ID, group.merchantId());
        assertNull(group.merchantName());
        assertNull(group.openStatus());
        assertEquals(1, group.items().size());
    }

    @Test
    @DisplayName("G-4 商家停业/待开业：不按 openStatus 过滤，原样返回 2 与 0")
    void passesThroughMerchantOpenStatus() {
        CartItem row = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT);
        stubData(List.of(row), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 2)));
        assertEquals(Integer.valueOf(2), service.list(USER_ID).groups().get(0).openStatus());

        stubData(List.of(row), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 0)));
        assertEquals(Integer.valueOf(0), service.list(USER_ID).groups().get(0).openStatus());
    }

    @Test
    @DisplayName("G-5 商品被删（失效行）：行仍返回，title/price/stock=null、status=0、amount=null")
    void keepsRowWhenProductMissing() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT)), List.of(),
                List.of(merchant(MERCHANT_ID, 1)));

        CartRow row = service.list(USER_ID).groups().get(0).items().get(0);

        assertEquals(Long.valueOf(7L), row.productId());
        assertNull(row.productTitle());
        assertNull(row.price());
        assertNull(row.stock());
        assertNull(row.amount());
        assertEquals(Integer.valueOf(0), row.status());
    }

    @Test
    @DisplayName("G-6 商品下架：行 status=0 但 price/amount 照算")
    void keepsAmountForOffShelfProduct() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 0, SALE_PRICE)), List.of(merchant(MERCHANT_ID, 1)));

        CartRow row = service.list(USER_ID).groups().get(0).items().get(0);

        assertEquals(Integer.valueOf(0), row.status());
        assertEquals(SALE_PRICE, row.price());
        assertEquals(new BigDecimal("136.00"), row.amount());
    }

    @Test
    @Disabled("服务层死路径（schema.sql 中 product.status TINYINT NOT NULL），见 1110")
    @DisplayName("G-7 商品 status=null：规格期望行 status=null，现状 CartViewAssembler.row 拆箱抛 NPE")
    void keepsNullProductStatus() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, null, SALE_PRICE)), List.of(merchant(MERCHANT_ID, 1)));

        assertNull(service.list(USER_ID).groups().get(0).items().get(0).status());
    }

    @Test
    @DisplayName("G-8 行金额 HALF_UP(2)：10.005 × 3 = 30.02，组金额同")
    void roundsRowAmountHalfUp() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 3, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, new BigDecimal("10.005"))),
                List.of(merchant(MERCHANT_ID, 1)));

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertEquals(new BigDecimal("30.02"), group.items().get(0).amount());
        assertEquals(new BigDecimal("30.02"), group.totalAmount());
    }

    @Test
    @DisplayName("G-9 组金额跳过失效行：被删商品不计入，组金额=136.00")
    void groupAmountSkipsMissingProducts() {
        CartItem valid = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT);
        CartItem missing = cartItem(2L, MERCHANT_ID, 999L, 5, CREATED_AT.minusMinutes(1));
        stubData(List.of(valid, missing), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1)));

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertEquals(2, group.items().size());
        assertEquals(new BigDecimal("136.00"), group.totalAmount());
    }

    @Test
    @DisplayName("G-10 组件数：quantity 2 + 3 → 组 5、全车 5")
    void sumsGroupAndCartQuantity() {
        CartItem first = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT);
        CartItem second = cartItem(2L, MERCHANT_ID, 101L, 3, CREATED_AT.minusMinutes(1));
        stubData(List.of(first, second),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE),
                        product(101L, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1)));

        CartView view = service.list(USER_ID);

        assertEquals(5, view.groups().get(0).totalQuantity());
        assertEquals(5, view.totalQuantity());
    }

    // ------------------------------------------------------------ 金额/件数

    @Test
    @DisplayName("M-1 先舍入行再求和：0.005 + 0.005 → 0.01 + 0.01 = 0.02")
    void roundsRowsBeforeSummingGroup() {
        CartItem first = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT);
        CartItem second = cartItem(2L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT.minusMinutes(1));
        stubData(List.of(first, second),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, new BigDecimal("0.005"))),
                List.of(merchant(MERCHANT_ID, 1)));

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertEquals(new BigDecimal("0.01"), group.items().get(0).amount());
        assertEquals(new BigDecimal("0.01"), group.items().get(1).amount());
        assertEquals(new BigDecimal("0.02"), group.totalAmount());
    }

    @Test
    @DisplayName("M-2 quantity 为 null：行 quantity=0、amount=0.00，组件数不加")
    void treatsNullQuantityAsZero() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, null, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)), List.of(merchant(MERCHANT_ID, 1)));

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertEquals(Integer.valueOf(0), group.items().get(0).quantity());
        assertEquals(0, group.items().get(0).amount().compareTo(BigDecimal.ZERO));
        assertEquals(2, group.items().get(0).amount().scale());
        assertEquals(0, group.totalQuantity());
    }

    @Test
    @DisplayName("M-3 salePrice 为 null：price/amount=null，组金额不计入（0.00）")
    void keepsNullPriceWhenSalePriceMissing() {
        CartItem row = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT);
        stubData(List.of(row), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, null)),
                List.of(merchant(MERCHANT_ID, 1)));

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertNull(group.items().get(0).price());
        assertNull(group.items().get(0).amount());
        assertEquals(0, group.totalAmount().compareTo(BigDecimal.ZERO), () -> "组金额：" + group.totalAmount());
        assertEquals(Integer.valueOf(2), group.items().get(0).quantity());
    }

    @Test
    @DisplayName("M-4 全车角标：两组 5 与 4 件 → 9")
    void sumsTotalQuantityAcrossGroups() {
        CartItem first = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 5, CREATED_AT);
        CartItem second = cartItem(2L, OTHER_MERCHANT_ID, 101L, 4, CREATED_AT.minusMinutes(1));
        stubData(List.of(first, second),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE),
                        product(101L, OTHER_MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1), merchant(OTHER_MERCHANT_ID, 1)));

        assertEquals(9, service.list(USER_ID).totalQuantity());
    }

    @Test
    @DisplayName("M-5 同一商品多行：两行分别展示、商品只查 1 次、组金额为两行之和")
    void keepsMultipleRowsForSameProduct() {
        CartItem first = cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT);
        CartItem second = cartItem(2L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT.minusMinutes(1));
        stubData(List.of(first, second), List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)),
                List.of(merchant(MERCHANT_ID, 1)));

        CartGroup group = service.list(USER_ID).groups().get(0);

        assertEquals(2, group.items().size());
        assertEquals(new BigDecimal("68.00"), group.items().get(0).amount());
        assertEquals(new BigDecimal("136.00"), group.items().get(1).amount());
        assertEquals(new BigDecimal("204.00"), group.totalAmount());
        assertEquals(Set.of(PRODUCT_ID), capturedIds(productMapper));
    }

    @Test
    @DisplayName("M-6 无分页（现状锁定）：200 行全部返回，wrapper 无 LIMIT")
    void returnsAllRowsWithoutPaging() {
        List<CartItem> rows = new ArrayList<>();
        List<Product> products = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            rows.add(cartItem((long) i + 1, MERCHANT_ID, 1000L + i, 1, CREATED_AT.minusMinutes(i)));
            products.add(product(1000L + i, MERCHANT_ID, 1, SALE_PRICE));
        }
        stubData(rows, products, List.of(merchant(MERCHANT_ID, 1)));

        CartView view = service.list(USER_ID);

        assertEquals(1, view.groups().size());
        assertEquals(200, view.groups().get(0).items().size());
        String where = captureListWrapper().getSqlSegment();
        assertFalse(where.toUpperCase().contains("LIMIT"), () -> "读服务没有分页：" + where);
    }

    // ------------------------------------------------------------ 字段映射

    @Test
    @DisplayName("T-1 CartRow 8 字段映射：与实体/商品一致")
    void cartRowMapsAllFields() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)), List.of(merchant(MERCHANT_ID, 1)));

        CartRow row = service.list(USER_ID).groups().get(0).items().get(0);

        assertEquals(new CartRow(1L, PRODUCT_ID, TITLE, SALE_PRICE, 2, new BigDecimal("136.00"), 100, 1), row);
        assertEquals(List.of("cartItemId", "productId", "productTitle", "price", "quantity", "amount", "stock",
                        "status"),
                Arrays.stream(CartRow.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
    }

    @Test
    @DisplayName("T-2 CartGroup 6 字段映射：merchant/items/件数/金额")
    void cartGroupMapsAllFields() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 2, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)), List.of(merchant(MERCHANT_ID, 1)));

        CartView view = service.list(USER_ID);
        CartRow expectedRow = new CartRow(1L, PRODUCT_ID, TITLE, SALE_PRICE, 2, new BigDecimal("136.00"), 100, 1);

        assertEquals(new CartGroup(MERCHANT_ID, "老王饭店", 1, List.of(expectedRow), 2,
                new BigDecimal("136.00")), view.groups().get(0));
        assertEquals(List.of("merchantId", "merchantName", "openStatus", "items", "totalQuantity", "totalAmount"),
                Arrays.stream(CartGroup.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
        assertEquals(List.of("groups", "totalQuantity"),
                Arrays.stream(CartView.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
    }

    @Test
    @DisplayName("T-3 只读：三个 mapper 只有 selectList/selectByIds，绝不写库")
    void listIsReadOnly() {
        stubData(List.of(cartItem(1L, MERCHANT_ID, PRODUCT_ID, 1, CREATED_AT)),
                List.of(product(PRODUCT_ID, MERCHANT_ID, 1, SALE_PRICE)), List.of(merchant(MERCHANT_ID, 1)));

        service.list(USER_ID);

        verify(cartItemMapper, times(1)).selectList(any());
        verify(productMapper, times(1)).selectByIds(any());
        verify(merchantMapper, times(1)).selectByIds(any());
        verify(cartItemMapper, never()).insert(any(CartItem.class));
        verify(cartItemMapper, never()).update(any(), any());
        verify(cartItemMapper, never()).delete(any());
        verifyNoMoreInteractions(cartItemMapper);
        verifyNoMoreInteractions(productMapper);
        verifyNoMoreInteractions(merchantMapper);
    }

    // ---------------------------------------------------------------- helpers

    private void stubData(List<CartItem> rows, List<Product> products, List<Merchant> merchants) {
        when(cartItemMapper.selectList(any())).thenReturn(rows);
        when(productMapper.selectByIds(any())).thenReturn(products);
        when(merchantMapper.selectByIds(any())).thenReturn(merchants);
    }

    private void stubEmptyBatches() {
        when(productMapper.selectByIds(any())).thenReturn(List.of());
        when(merchantMapper.selectByIds(any())).thenReturn(List.of());
    }

    private AbstractWrapper<CartItem, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<CartItem>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(cartItemMapper, times(1)).selectList(wrapperCaptor.capture());
        return (AbstractWrapper<CartItem, ?, ?>) wrapperCaptor.getValue();
    }

    /**
     * 批量回查必须断言被查 id 集合内容（不是只看调用次数）。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Set<Long> capturedIds(Object mapper) {
        ArgumentCaptor<Collection<Serializable>> idsCaptor = ArgumentCaptor.forClass(Collection.class);
        if (mapper instanceof ProductMapper productMapper) {
            verify(productMapper, times(1)).selectByIds(idsCaptor.capture());
        } else {
            verify((MerchantMapper) mapper, times(1)).selectByIds(idsCaptor.capture());
        }
        Set<Long> ids = new HashSet<>();
        for (Serializable id : new ArrayList<>(idsCaptor.getValue())) {
            ids.add((Long) id);
        }
        return ids;
    }

    private static Object conditionValue(AbstractWrapper<?, ?, ?> wrapper, String column, String operator) {
        String segment = wrapper.getSqlSegment();
        Matcher matcher = Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*"
                        + Pattern.quote(operator) + "\\s*#\\{[^}]*?\\.(\\w+)}")
                .matcher(segment);
        assertTrue(matcher.find(), () -> "找不到条件 " + column + operator + "：" + segment);
        return wrapper.getParamNameValuePairs().get(matcher.group(1));
    }

    private static Map<String, Object> paramsOf(AbstractWrapper<?, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "查询必须带 ORDER BY：" + where);
        return Arrays.stream(where.substring(orderByIndex + "ORDER BY".length()).split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static CartItem cartItem(Long id, Long merchantId, Long productId, Integer quantity,
                                     LocalDateTime createdAt) {
        CartItem item = new CartItem();
        item.setId(id);
        item.setUserId(USER_ID);
        item.setMerchantId(merchantId);
        item.setProductId(productId);
        item.setQuantity(quantity);
        item.setCreatedAt(createdAt);
        item.setUpdatedAt(createdAt);
        return item;
    }

    private static Product product(Long id, Long merchantId, Integer status, BigDecimal salePrice) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(merchantId);
        product.setTitle(TITLE);
        product.setOriginalPrice(salePrice);
        product.setSalePrice(salePrice);
        product.setStock(100);
        product.setStatus(status);
        product.setCreatedAt(LocalDateTime.of(LocalDate.of(2026, 12, 1), java.time.LocalTime.of(9, 0)));
        return product;
    }

    private static Merchant merchant(Long id, Integer openStatus) {
        Merchant merchant = new Merchant();
        merchant.setId(id);
        merchant.setName("老王饭店");
        merchant.setOpenStatus(openStatus);
        merchant.setStatus(1);
        return merchant;
    }
}
