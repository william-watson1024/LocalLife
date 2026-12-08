package com.locallife.cart.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.cart.entity.CartItem;
import com.locallife.cart.mapper.CartItemMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 购物车写入服务的单元测试：加购累加、改数量（0=删除）、删除、按商家/全部清空、角标件数。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 数量文案随配置动态拼接（注意 U+2013 短破折号「–」）；
 * ② add 的数量校验先于商品查询、累加超限单独报错、merchantId 取自商品行而非前端；
 * ③ updateQuantity 的 null 视为 0（删除）、0 删除幂等但 &gt;0 命中 0 行才 404；
 * ④ remove/clear 只按 user_id(+merchant_id) 过滤，不带 merchant_id 的多余条件。
 */
class CartServiceTest {

    private static final Long USER_ID = 9L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long PRODUCT_ID = 7L;
    private static final String TITLE = "水煮鱼";
    private static final String RANGE_MESSAGE = "购买数量需在 1–9 之间";
    private static final String PER_PRODUCT_MESSAGE = "单个商品最多购买 9 件";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private static final Pattern SET_PATTERN = Pattern.compile("(?<![\\w])([a-z_]+)=#\\{[^}]*?\\.(\\w+)}");

    private CartItemMapper cartItemMapper;
    private ProductMapper productMapper;
    private CartService service;

    /**
     * 所有写方法都会构造 CartItem 的 lambda wrapper，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initCartItemTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CartItem.class);
    }

    @BeforeEach
    void setUp() {
        cartItemMapper = mock(CartItemMapper.class);
        productMapper = mock(ProductMapper.class);
        service = new CartService(cartItemMapper, productMapper);
        ReflectionTestUtils.setField(service, "maxQuantity", 9);
    }

    // -------------------------------------------------------------------- add

    @Test
    @DisplayName("A-1 正常加购（数量缺省 1）：merchantId 取商品行，返回二次回读的数量与总件数")
    void addDefaultsQuantityToOne() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(1));
        when(cartItemMapper.selectOwned(USER_ID, PRODUCT_ID)).thenReturn(null, cartItem(1));
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(5);

        CartService.AddResult result = service.add(USER_ID, PRODUCT_ID, null);

        assertEquals(new CartService.AddResult(5, 1L, PRODUCT_ID, 1), result);
        verify(cartItemMapper, times(1)).insertOrAccumulate(USER_ID, MERCHANT_ID, PRODUCT_ID, 1, 9);
        verify(cartItemMapper, times(2)).selectOwned(USER_ID, PRODUCT_ID);
        verify(cartItemMapper, times(1)).totalQuantity(USER_ID);
    }

    @Test
    @DisplayName("A-2 已有行累加未超限：按入参数量累加，数量取二次回读值")
    void addAccumulatesExistingRow() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(1));
        when(cartItemMapper.selectOwned(USER_ID, PRODUCT_ID)).thenReturn(cartItem(3), cartItem(5));
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(5);

        CartService.AddResult result = service.add(USER_ID, PRODUCT_ID, 2);

        assertEquals(new CartService.AddResult(5, 1L, PRODUCT_ID, 5), result);
        verify(cartItemMapper, times(1)).insertOrAccumulate(USER_ID, MERCHANT_ID, PRODUCT_ID, 2, 9);
    }

    @Test
    @DisplayName("A-3 累加超限：PARAM_ERROR「单个商品最多购买 9 件」，不写库不统计")
    void addRejectsAccumulatedOverflow() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(1));
        when(cartItemMapper.selectOwned(USER_ID, PRODUCT_ID)).thenReturn(cartItem(8));

        assertBizError(ResultCode.PARAM_ERROR, PER_PRODUCT_MESSAGE,
                () -> service.add(USER_ID, PRODUCT_ID, 2));

        verify(cartItemMapper, never()).insertOrAccumulate(any(), any(), any(), anyInt(), anyInt());
        verify(cartItemMapper, never()).totalQuantity(any());
    }

    @Test
    @DisplayName("A-4 新增数量超上限：数量校验先于商品查询")
    void addRejectsQuantityAboveLimitBeforeQueryingProduct() {
        assertBizError(ResultCode.PARAM_ERROR, RANGE_MESSAGE, () -> service.add(USER_ID, PRODUCT_ID, 10));

        verifyNoInteractions(productMapper, cartItemMapper);
    }

    @ParameterizedTest(name = "quantity={0}")
    @ValueSource(ints = {0, -1})
    @DisplayName("A-5 数量 0/负数：同一 400 文案，不查商品")
    void addRejectsNonPositiveQuantity(int quantity) {
        assertBizError(ResultCode.PARAM_ERROR, RANGE_MESSAGE, () -> service.add(USER_ID, PRODUCT_ID, quantity));

        verifyNoInteractions(productMapper, cartItemMapper);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("unavailableProducts")
    @DisplayName("A-6 商品不存在/已下架（status=0/null）：NOT_FOUND「套餐不存在或已下架」，不读写购物车")
    void addRejectsUnavailableProduct(Product product) {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product);

        assertBizError(ResultCode.NOT_FOUND, "套餐不存在或已下架",
                () -> service.add(USER_ID, PRODUCT_ID, 1));

        verifyNoInteractions(cartItemMapper);
    }

    @Test
    @DisplayName("A-7 并发删除后回读为空：返回 cartItemId=null、quantity=0，不 NPE")
    void addToleratesMissingRowAfterInsert() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(1));
        when(cartItemMapper.selectOwned(USER_ID, PRODUCT_ID)).thenReturn(null, null);
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(0);

        CartService.AddResult result = service.add(USER_ID, PRODUCT_ID, 1);

        assertEquals(new CartService.AddResult(0, null, PRODUCT_ID, 0), result);
        assertNull(result.cartItemId());
        assertEquals(Integer.valueOf(0), result.quantity());
    }

    @Test
    @DisplayName("A-8 上限来自配置：注入 5 后文案动态拼接 1–5 / 最多 5 件")
    void addUsesConfiguredMaxQuantityInMessages() {
        ReflectionTestUtils.setField(service, "maxQuantity", 5);

        assertBizError(ResultCode.PARAM_ERROR, "购买数量需在 1–5 之间",
                () -> service.add(USER_ID, PRODUCT_ID, 6));
        verifyNoInteractions(productMapper);

        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(1));
        when(cartItemMapper.selectOwned(USER_ID, PRODUCT_ID)).thenReturn(cartItem(4));

        assertBizError(ResultCode.PARAM_ERROR, "单个商品最多购买 5 件",
                () -> service.add(USER_ID, PRODUCT_ID, 2));
        verify(cartItemMapper, never()).insertOrAccumulate(any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("A-9 merchantId 不信任前端：落库的 merchantId 来自商品行")
    void addUsesMerchantIdFromProductRow() {
        Product product = product(1);
        product.setMerchantId(8L);
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product);
        when(cartItemMapper.selectOwned(USER_ID, PRODUCT_ID)).thenReturn(null, cartItem(1));
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(1);

        service.add(USER_ID, PRODUCT_ID, 1);

        verify(cartItemMapper, times(1)).insertOrAccumulate(USER_ID, 8L, PRODUCT_ID, 1, 9);
    }

    @Test
    @DisplayName("A-10 productId 为 null：查不到商品 → 404「套餐不存在或已下架」，不 NPE")
    void addRejectsNullProductId() {
        when(productMapper.selectById(null)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "套餐不存在或已下架", () -> service.add(USER_ID, null, 1));

        verify(cartItemMapper, never()).insertOrAccumulate(any(), any(), any(), anyInt(), anyInt());
    }

    // ---------------------------------------------------------- updateQuantity

    @Test
    @DisplayName("U-1 正常改数量：SET quantity=5，WHERE user_id+product_id，返回总件数")
    void updateQuantityWritesNewValue() {
        when(cartItemMapper.update(isNull(), any())).thenReturn(1);
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(7);

        CartService.CountView view = service.updateQuantity(USER_ID, PRODUCT_ID, 5);

        assertEquals(new CartService.CountView(7), view);
        AbstractWrapper<CartItem, ?, ?> wrapper = captureUpdateWrapper();
        assertEquals(Map.of("quantity", 5), setValues(wrapper));
        assertEquals(USER_ID, conditionValue(wrapper, "user_id", "="));
        assertEquals(PRODUCT_ID, conditionValue(wrapper, "product_id", "="));
        verify(cartItemMapper, never()).delete(any());
    }

    @Test
    @DisplayName("U-2 数量 0：走删除分支，不 update，返回总件数")
    void updateQuantityZeroDeletesRow() {
        when(cartItemMapper.delete(any())).thenReturn(1);
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(2);

        CartService.CountView view = service.updateQuantity(USER_ID, PRODUCT_ID, 0);

        assertEquals(new CartService.CountView(2), view);
        AbstractWrapper<CartItem, ?, ?> wrapper = captureDeleteWrapper();
        assertEquals(USER_ID, conditionValue(wrapper, "user_id", "="));
        assertEquals(PRODUCT_ID, conditionValue(wrapper, "product_id", "="));
        verify(cartItemMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-3 数量 null：等同 0 走删除分支，不抛 400")
    void updateQuantityNullDeletesRow() {
        when(cartItemMapper.delete(any())).thenReturn(1);
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(3);

        CartService.CountView view = service.updateQuantity(USER_ID, PRODUCT_ID, null);

        assertEquals(new CartService.CountView(3), view);
        verify(cartItemMapper, times(1)).delete(any());
        verify(cartItemMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-4 数量为负：PARAM_ERROR「数量不能小于 0」，不写库")
    void updateQuantityRejectsNegative() {
        assertBizError(ResultCode.PARAM_ERROR, "数量不能小于 0",
                () -> service.updateQuantity(USER_ID, PRODUCT_ID, -1));

        verify(cartItemMapper, never()).delete(any());
        verify(cartItemMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-5 超上限：默认报 1–9，注入 5 后报 1–5，均不写库")
    void updateQuantityRejectsAboveLimit() {
        assertBizError(ResultCode.PARAM_ERROR, RANGE_MESSAGE,
                () -> service.updateQuantity(USER_ID, PRODUCT_ID, 10));

        ReflectionTestUtils.setField(service, "maxQuantity", 5);
        assertBizError(ResultCode.PARAM_ERROR, "购买数量需在 1–5 之间",
                () -> service.updateQuantity(USER_ID, PRODUCT_ID, 6));

        verify(cartItemMapper, never()).delete(any());
        verify(cartItemMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-6 没有该行：NOT_FOUND「购物车中没有该商品」，不统计")
    void updateQuantityRejectsMissingRow() {
        when(cartItemMapper.update(isNull(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "购物车中没有该商品",
                () -> service.updateQuantity(USER_ID, PRODUCT_ID, 3));

        verify(cartItemMapper, never()).totalQuantity(any());
    }

    @Test
    @DisplayName("U-7 数量 0 删除但行不存在：不抛 404，仍返回总件数（幂等）")
    void updateQuantityZeroIsIdempotent() {
        when(cartItemMapper.delete(any())).thenReturn(0);
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(4);

        assertEquals(new CartService.CountView(4), service.updateQuantity(USER_ID, PRODUCT_ID, 0));
        verify(cartItemMapper, times(1)).delete(any());
    }

    @Test
    @DisplayName("U-8 productId 为 null：>0 报 404，=0 静默删除并返回总数（同参数两种结果）")
    void updateQuantityHandlesNullProductIdInconsistently() {
        when(cartItemMapper.update(isNull(), any())).thenReturn(0);
        assertBizError(ResultCode.NOT_FOUND, "购物车中没有该商品",
                () -> service.updateQuantity(USER_ID, null, 3));
        assertNull(conditionValue(captureUpdateWrapper(), "product_id", "="), "product_id 应绑定 null");

        when(cartItemMapper.delete(any())).thenReturn(0);
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(2);
        assertEquals(new CartService.CountView(2), service.updateQuantity(USER_ID, null, 0));
        assertNull(conditionValue(captureDeleteWrapper(), "product_id", "="));
    }

    // ----------------------------------------------------------------- remove

    @Test
    @DisplayName("R-1 正常删除：delete 按 user_id + product_id")
    void removeDeletesOwnedRow() {
        when(cartItemMapper.delete(any())).thenReturn(1);

        service.remove(USER_ID, PRODUCT_ID);

        AbstractWrapper<CartItem, ?, ?> wrapper = captureDeleteWrapper();
        assertEquals(USER_ID, conditionValue(wrapper, "user_id", "="));
        assertEquals(PRODUCT_ID, conditionValue(wrapper, "product_id", "="));
    }

    @Test
    @DisplayName("R-2 productId 为 null：PARAM_ERROR「缺少商品」，不写库")
    void removeRejectsNullProductId() {
        assertBizError(ResultCode.PARAM_ERROR, "缺少商品", () -> service.remove(USER_ID, null));

        verifyNoInteractions(cartItemMapper);
    }

    @Test
    @DisplayName("R-3 行不存在：幂等，不抛异常")
    void removeIsIdempotent() {
        when(cartItemMapper.delete(any())).thenReturn(0);

        service.remove(USER_ID, PRODUCT_ID);

        verify(cartItemMapper, times(1)).delete(any());
    }

    @Test
    @DisplayName("R-4 归属断言：参数只有 user_id 与 product_id，不含 merchant_id")
    void removeUsesOnlyUserAndProduct() {
        when(cartItemMapper.delete(any())).thenReturn(1);

        service.remove(USER_ID, PRODUCT_ID);

        AbstractWrapper<CartItem, ?, ?> wrapper = captureDeleteWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "user_id"), () -> "应含 user_id：" + where);
        assertTrue(hasCondition(where, "product_id"), () -> "应含 product_id：" + where);
        assertFalse(hasCondition(where, "merchant_id"), () -> "删除不应带 merchant_id：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "只应绑定 user_id 与 product_id：" + params);
        assertTrue(params.containsValue(USER_ID));
        assertTrue(params.containsValue(PRODUCT_ID));
    }

    // ------------------------------------------------------------------ clear

    @Test
    @DisplayName("C-1 清空全部：delete 只带 user_id")
    void clearAllDeletesByUser() {
        when(cartItemMapper.delete(any())).thenReturn(3);

        service.clear(USER_ID, null);

        AbstractWrapper<CartItem, ?, ?> wrapper = captureDeleteWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "user_id"), () -> "应含 user_id：" + where);
        assertFalse(hasCondition(where, "merchant_id"), () -> "清空全部不应带 merchant_id：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 user_id：" + params);
        assertTrue(params.containsValue(USER_ID));
    }

    @Test
    @DisplayName("C-2 按商家清空：delete 带 user_id + merchant_id")
    void clearByMerchantDeletesOwnedMerchantRows() {
        when(cartItemMapper.delete(any())).thenReturn(1);

        service.clear(USER_ID, MERCHANT_ID);

        AbstractWrapper<CartItem, ?, ?> wrapper = captureDeleteWrapper();
        assertEquals(USER_ID, conditionValue(wrapper, "user_id", "="));
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
    }

    @ParameterizedTest(name = "merchantId={0}")
    @ValueSource(longs = {0L, -1L})
    @DisplayName("C-3 商家非法（0/-1）：PARAM_ERROR「商家不正确」，不写库")
    void clearRejectsInvalidMerchant(long merchantId) {
        assertBizError(ResultCode.PARAM_ERROR, "商家不正确", () -> service.clear(USER_ID, merchantId));

        verifyNoInteractions(cartItemMapper);
    }

    @Test
    @DisplayName("C-4 空购物车清空：幂等，不抛异常")
    void clearIsIdempotent() {
        when(cartItemMapper.delete(any())).thenReturn(0);

        service.clear(USER_ID, null);

        verify(cartItemMapper, times(1)).delete(any());
    }

    @Test
    @DisplayName("C-5 商家无对应行：仍返回 void，不抛异常")
    void clearToleratesMerchantWithoutRows() {
        when(cartItemMapper.delete(any())).thenReturn(0);

        service.clear(USER_ID, MERCHANT_ID);

        verify(cartItemMapper, times(1)).delete(any());
    }

    // ------------------------------------------------------------------ count

    @Test
    @DisplayName("N-1 角标正常：返回件数合计")
    void countReturnsTotalQuantity() {
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(7);

        assertEquals(new CartService.CountView(7), service.count(USER_ID));
        verify(cartItemMapper, times(1)).totalQuantity(USER_ID);
    }

    @Test
    @DisplayName("N-2 空购物车：返回 0")
    void countReturnsZeroForEmptyCart() {
        when(cartItemMapper.totalQuantity(USER_ID)).thenReturn(0);

        assertEquals(new CartService.CountView(0), service.count(USER_ID));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<CartItem, ?, ?> captureDeleteWrapper() {
        ArgumentCaptor<Wrapper<CartItem>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(cartItemMapper, times(1)).delete(wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<CartItem, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<CartItem>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(cartItemMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<CartItem, ?, ?> detailOf(Wrapper<CartItem> wrapper) {
        return (AbstractWrapper<CartItem, ?, ?>) wrapper;
    }

    /**
     * 把 {@code SET col=#{...MPGENVALn}} 解析成 列名 → 绑定值，避免依赖列顺序。
     */
    private static Map<String, Object> setValues(AbstractWrapper<CartItem, ?, ?> wrapper) {
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        Matcher matcher = SET_PATTERN.matcher(wrapper.getSqlSet());
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        assertFalse(values.isEmpty(), () -> "未能解析 SET 子句：" + wrapper.getSqlSet());
        return values;
    }

    /**
     * 从 WHERE 片段取出「某列 比较符 占位符」的绑定值，精确定位而不是靠值搜索。
     */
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

    private static boolean hasCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static Product product(Integer status) {
        Product product = new Product();
        product.setId(PRODUCT_ID);
        product.setMerchantId(MERCHANT_ID);
        product.setTitle(TITLE);
        product.setDescription("");
        product.setOriginalPrice(new BigDecimal("88.00"));
        product.setSalePrice(new BigDecimal("68.00"));
        product.setStock(100);
        product.setSoldCount(0);
        product.setStatus(status);
        product.setCreatedAt(CREATED_AT);
        return product;
    }

    private static CartItem cartItem(Integer quantity) {
        CartItem item = new CartItem();
        item.setId(1L);
        item.setUserId(USER_ID);
        item.setMerchantId(MERCHANT_ID);
        item.setProductId(PRODUCT_ID);
        item.setQuantity(quantity);
        item.setCreatedAt(CREATED_AT);
        item.setUpdatedAt(CREATED_AT);
        return item;
    }

    private static Stream<Arguments> unavailableProducts() {
        return Stream.of(
                Arguments.of((Product) null),
                Arguments.of(product(0)),
                Arguments.of(product(null)));
    }
}
