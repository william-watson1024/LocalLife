package com.locallife.product.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商家菜品服务的单元测试：本店列表（含已下架）、新建、全量编辑 5 字段、上下架。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 归属校验下推 SQL（WHERE 同时带 id + merchant_id），0 行即 404
 * 且不回查；② create 只写内存对象不回读，status 缺省 1、soldCount 恒 0；③ update 是全量覆盖 5 字段
 * （不含 status/id/soldCount）；④ 服务层只校验「售价 ≤ 原价」，其余值域交给 DTO。
 */
class MerchantProductServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final Long PRODUCT_ID = 10L;
    private static final String TITLE = "水煮鱼";
    private static final BigDecimal ORIGINAL_PRICE = new BigDecimal("88.00");
    private static final BigDecimal SALE_PRICE = new BigDecimal("68.00");
    private static final int STATUS_ON_SALE = 1;
    private static final int STATUS_OFF_SHELF = 0;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private ProductMapper productMapper;
    private MerchantProductService service;

    /**
     * 四个方法都会构造 lambda wrapper，纯单测必须先注册 Product 表元数据。
     */
    @BeforeAll
    static void initProductTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Product.class);
    }

    @BeforeEach
    void setUp() {
        productMapper = mock(ProductMapper.class);
        service = new MerchantProductService(productMapper);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常列表：恒按 merchant_id 过滤、created_at/id 倒序，无 status/LIKE 条件")
    void listReturnsMerchantProducts() {
        Product first = product(1L, STATUS_ON_SALE);
        Product second = product(2L, STATUS_OFF_SHELF);
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<Product> result = service.list(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));

        AbstractWrapper<Product, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertFalse(hasCondition(where, "status"), () -> "无状态筛选：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词不应有 LIKE：" + where);
        assertEquals(1, paramsOf(wrapper).size(), () -> "只绑定 merchant_id：" + paramsOf(wrapper));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {0, 1})
    @DisplayName("L-2 状态过滤：wrapper 含 status = ? 绑对应值，列表含已下架")
    void listFiltersByStatus(int status) {
        when(productMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(product(1L, status))));

        PageResult<Product> result = service.list(MERCHANT_ID, status, null, pageQuery("1", "20"));

        assertEquals(Integer.valueOf(status), result.records().get(0).getStatus());
        AbstractWrapper<Product, ?, ?> wrapper = captureListWrapper();
        assertEquals(status, conditionValue(wrapper, "status", "="));
    }

    @Test
    @DisplayName("L-3 关键词 trim + like：title LIKE %水煮%")
    void listFiltersByTrimmedKeyword() {
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, null, " 水煮 ", pageQuery("1", "20"));

        AbstractWrapper<Product, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasLike(where, "title"), () -> "应含 title LIKE：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "merchant_id + 关键词：" + params);
        assertTrue(params.containsValue("%水煮%"), () -> "LIKE 参数应为 trim 后包 %：" + params);
        assertFalse(params.containsValue(" 水煮 "));
    }

    @ParameterizedTest(name = "keyword={0}")
    @MethodSource("blankKeywords")
    @DisplayName("L-4 空白关键词：不加 LIKE，仍只查一次")
    void listSkipsBlankKeyword(String keyword) {
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, null, keyword, pageQuery("1", "20"));

        AbstractWrapper<Product, ?, ?> wrapper = captureListWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("LIKE"),
                () -> "空白关键词不应加 LIKE：" + wrapper.getSqlSegment());
        assertEquals(1, paramsOf(wrapper).size());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("L-5 非法状态：PARAM_ERROR「状态不正确」，不查库")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.list(MERCHANT_ID, status, null, pageQuery("1", "20")));

        verifyNoInteractions(productMapper);
    }

    @Test
    @DisplayName("L-6 空页与分页钳制：records=[]、hasMore=false、传出 Page 为 1/100")
    void listReturnsEmptyPageWithClampedPaging() {
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        PageResult<Product> result = service.list(MERCHANT_ID, null, null, pageQuery("0", "1000"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(productMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @DisplayName("L-7 merchantId 为 null：不抛异常，仍拼 merchant_id 并绑定 null，返回空页")
    void listBindsNullMerchantId() {
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<Product> result = service.list(null, null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<Product, ?, ?> wrapper = captureListWrapper();
        assertTrue(hasCondition(wrapper.getSqlSegment(), "merchant_id"),
                () -> "merchantId 为空也必须拼条件：" + wrapper.getSqlSegment());
        assertNull(conditionValue(wrapper, "merchant_id", "="), "merchant_id 应绑定 null");
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("L-7b query 为 null：NPE（query.toPage），不查库")
    void listFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.list(MERCHANT_ID, null, null, null));

        verify(productMapper, never()).selectPage(any(), any());
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("C-1 正常新建：title trim、description 空白归一空串、status 缺省 1、soldCount=0、不回读")
    void createPersistsProduct() {
        Product created = service.create(MERCHANT_ID, createRequest(" 水煮鱼 ", "  ", ORIGINAL_PRICE,
                SALE_PRICE, 100, null));

        ArgumentCaptor<Product> insertCaptor = ArgumentCaptor.forClass(Product.class);
        verify(productMapper, times(1)).insert(insertCaptor.capture());
        Product inserted = insertCaptor.getValue();
        assertSame(inserted, created);
        assertEquals(MERCHANT_ID, inserted.getMerchantId());
        assertEquals(TITLE, inserted.getTitle());
        assertEquals("", inserted.getDescription());
        assertEquals(ORIGINAL_PRICE, inserted.getOriginalPrice());
        assertEquals(SALE_PRICE, inserted.getSalePrice());
        assertEquals(Integer.valueOf(100), inserted.getStock());
        assertEquals(Integer.valueOf(0), inserted.getSoldCount());
        assertEquals(Integer.valueOf(STATUS_ON_SALE), inserted.getStatus());
        assertNull(inserted.getId(), "create 不回读，id 由 DB 填充");
        verify(productMapper, never()).selectOne(any());
        verify(productMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("C-2 显式下架创建：status=0 原样落库")
    void createHonoursExplicitOffShelfStatus() {
        service.create(MERCHANT_ID, createRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100, 0));

        ArgumentCaptor<Product> insertCaptor = ArgumentCaptor.forClass(Product.class);
        verify(productMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(Integer.valueOf(STATUS_OFF_SHELF), insertCaptor.getValue().getStatus());
    }

    @Test
    @DisplayName("C-3 售价高于原价：PARAM_ERROR「售价不能高于原价」，不 insert")
    void createRejectsSaleAboveOriginal() {
        assertBizError(ResultCode.PARAM_ERROR, "售价不能高于原价",
                () -> service.create(MERCHANT_ID, createRequest(TITLE, "", new BigDecimal("10"),
                        new BigDecimal("10.01"), 100, null)));

        verifyNoInteractions(productMapper);
    }

    @Test
    @DisplayName("C-4 售价等于原价：compareTo 相等放行")
    void createAllowsEqualPrices() {
        service.create(MERCHANT_ID, createRequest(TITLE, "", new BigDecimal("10"), new BigDecimal("10"), 100,
                null));

        verify(productMapper, times(1)).insert(any(Product.class));
    }

    @ParameterizedTest(name = "original={0}, sale={1}")
    @MethodSource("nullPriceCases")
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("C-5 价格为 null：抛 NPE（compareTo），不 insert")
    void createFailsOnNullPrice(BigDecimal originalPrice, BigDecimal salePrice) {
        assertThrows(NullPointerException.class,
                () -> service.create(MERCHANT_ID, createRequest(TITLE, "", originalPrice, salePrice, 100, null)));

        verify(productMapper, never()).insert(any(Product.class));
    }

    @ParameterizedTest(name = "original={0}, sale={1}")
    @MethodSource("lenientPriceCases")
    @DisplayName("C-6 服务层不校验价格正负与小数位：只要售价 ≤ 原价就原样落库")
    void createSkipsPriceRangeValidation(BigDecimal originalPrice, BigDecimal salePrice) {
        service.create(MERCHANT_ID, createRequest(TITLE, "", originalPrice, salePrice, 100, null));

        ArgumentCaptor<Product> insertCaptor = ArgumentCaptor.forClass(Product.class);
        verify(productMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(originalPrice, insertCaptor.getValue().getOriginalPrice());
        assertEquals(salePrice, insertCaptor.getValue().getSalePrice());
    }

    @Test
    @DisplayName("C-7 服务层不校验 status 值域：status=5 原样落库（DTO @Min/@Max 才拦）")
    void createSkipsStatusValidation() {
        service.create(MERCHANT_ID, createRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100, 5));

        ArgumentCaptor<Product> insertCaptor = ArgumentCaptor.forClass(Product.class);
        verify(productMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(Integer.valueOf(5), insertCaptor.getValue().getStatus());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {-1})
    @DisplayName("C-8 库存为 null/负数：不抛异常，原样落库（DTO @StockQuantity 才拦）")
    void createSkipsStockValidation(Integer stock) {
        service.create(MERCHANT_ID, createRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, stock, null));

        ArgumentCaptor<Product> insertCaptor = ArgumentCaptor.forClass(Product.class);
        verify(productMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(stock, insertCaptor.getValue().getStock());
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("U-1 正常编辑：patch 只含 5 个字段，WHERE id+merchant_id，回读返回")
    void updateOverwritesFiveFields() {
        Product updated = product(PRODUCT_ID, STATUS_ON_SALE);
        updated.setTitle("新菜");
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(updated);

        Product result = service.update(MERCHANT_ID, PRODUCT_ID,
                updateRequest(" 新菜 ", " 描述 ", ORIGINAL_PRICE, SALE_PRICE, 50));

        assertSame(updated, result);
        Product patch = captureUpdatePatch();
        assertEquals("新菜", patch.getTitle());
        assertEquals("描述", patch.getDescription());
        assertEquals(ORIGINAL_PRICE, patch.getOriginalPrice());
        assertEquals(SALE_PRICE, patch.getSalePrice());
        assertEquals(Integer.valueOf(50), patch.getStock());
        assertNull(patch.getId(), "id 只能出现在 WHERE");
        assertNull(patch.getMerchantId());
        assertNull(patch.getStatus(), "编辑不改上下架");
        assertNull(patch.getSoldCount());
        AbstractWrapper<Product, ?, ?> wrapper = captureUpdateWrapper();
        assertEquals(PRODUCT_ID, conditionValue(wrapper, "id", "="));
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        verify(productMapper, times(1)).selectOne(any());
    }

    @Test
    @DisplayName("U-2 售价高于原价：PARAM_ERROR「售价不能高于原价」，不 update 不回读")
    void updateRejectsSaleAboveOriginal() {
        assertBizError(ResultCode.PARAM_ERROR, "售价不能高于原价",
                () -> service.update(MERCHANT_ID, PRODUCT_ID,
                        updateRequest(TITLE, "", new BigDecimal("10"), new BigDecimal("11"), 100)));

        verify(productMapper, never()).update(any(), any());
        verify(productMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("U-3 不存在/非本店：NOT_FOUND「菜品不存在」，不回读（不暴露是否存在）")
    void updateRejectsUnmatchedRow() {
        when(productMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.update(MERCHANT_ID, PRODUCT_ID,
                        updateRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100)));

        verify(productMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("U-4 更新后回读为空：NOT_FOUND「菜品不存在」，update 已执行")
    void updateRejectsDeletedAfterUpdate() {
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.update(MERCHANT_ID, PRODUCT_ID,
                        updateRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100)));

        verify(productMapper, times(1)).update(any(), any());
    }

    @Test
    @DisplayName("U-5 id 为 null：WHERE id = null → 0 行 → 404，不 NPE")
    void updateToleratesNullId() {
        when(productMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.update(MERCHANT_ID, null,
                        updateRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100)));

        AbstractWrapper<Product, ?, ?> wrapper = captureUpdateWrapper();
        assertNull(conditionValue(wrapper, "id", "="), "id 应绑定 null");
    }

    @Test
    @DisplayName("U-6 merchantId 为 null：WHERE merchant_id = null → 0 行 → 404")
    void updateToleratesNullMerchantId() {
        when(productMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.update(null, PRODUCT_ID,
                        updateRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100)));

        assertNull(conditionValue(captureUpdateWrapper(), "merchant_id", "="));
    }

    @Test
    @DisplayName("U-7 同值更新：匹配行数 1 → 不报 404，正常回读返回")
    void updateAllowsSameValue() {
        Product unchanged = product(PRODUCT_ID, STATUS_ON_SALE);
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(unchanged);

        Product result = service.update(MERCHANT_ID, PRODUCT_ID,
                updateRequest(TITLE, "", ORIGINAL_PRICE, SALE_PRICE, 100));

        assertSame(unchanged, result);
        verify(productMapper, times(1)).update(any(), any());
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("U-8 title 为 null：抛 NPE（title.trim），不 update")
    void updateFailsOnNullTitle() {
        assertThrows(NullPointerException.class,
                () -> service.update(MERCHANT_ID, PRODUCT_ID,
                        updateRequest(null, "", ORIGINAL_PRICE, SALE_PRICE, 100)));

        verify(productMapper, never()).update(any(), any());
    }

    // ----------------------------------------------------------- updateStatus

    @Test
    @DisplayName("S-1 下架（1→0）：patch 只含 status=0，WHERE id+merchant_id，回读返回")
    void updateStatusOffShelvesProduct() {
        Product updated = product(PRODUCT_ID, STATUS_OFF_SHELF);
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(updated);

        Product result = service.updateStatus(MERCHANT_ID, PRODUCT_ID, STATUS_OFF_SHELF);

        assertEquals(Integer.valueOf(STATUS_OFF_SHELF), result.getStatus());
        Product patch = captureUpdatePatch();
        assertEquals(Integer.valueOf(0), patch.getStatus());
        assertNull(patch.getId());
        assertNull(patch.getTitle());
        assertNull(patch.getMerchantId());
        AbstractWrapper<Product, ?, ?> wrapper = captureUpdateWrapper();
        assertEquals(PRODUCT_ID, conditionValue(wrapper, "id", "="));
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        verify(productMapper, times(1)).selectOne(any());
    }

    @Test
    @DisplayName("S-2 上架（0→1）：返回回读行的 status=1")
    void updateStatusPutsProductOnSale() {
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(product(PRODUCT_ID, STATUS_ON_SALE));

        Product result = service.updateStatus(MERCHANT_ID, PRODUCT_ID, STATUS_ON_SALE);

        assertEquals(Integer.valueOf(STATUS_ON_SALE), result.getStatus());
        assertEquals(Integer.valueOf(1), captureUpdatePatch().getStatus());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, 99})
    @DisplayName("S-3 服务层不校验状态值域：2/99 直接 SET 并回读（DTO @Min/@Max 才拦）")
    void updateStatusWritesAnyValue(int status) {
        Product updated = product(PRODUCT_ID, status);
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(updated);

        Product result = service.updateStatus(MERCHANT_ID, PRODUCT_ID, status);

        assertEquals(Integer.valueOf(status), result.getStatus());
        assertEquals(Integer.valueOf(status), captureUpdatePatch().getStatus());
    }

    @Test
    @DisplayName("S-4 id 为 null：0 行 → 404「菜品不存在」，不 NPE")
    void updateStatusToleratesNullId() {
        when(productMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.updateStatus(MERCHANT_ID, null, STATUS_ON_SALE));

        verify(productMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("S-5 非本店：0 行 → 404「菜品不存在」，不回读不泄露")
    void updateStatusRejectsForeignProduct() {
        when(productMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.updateStatus(MERCHANT_ID, PRODUCT_ID, STATUS_OFF_SHELF));

        verify(productMapper, times(1)).update(any(), any());
        verify(productMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("S-6 更新后回读为空：404「菜品不存在」，update 已 1 次")
    void updateStatusRejectsDeletedAfterUpdate() {
        when(productMapper.update(any(), any())).thenReturn(1);
        when(productMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.updateStatus(MERCHANT_ID, PRODUCT_ID, STATUS_OFF_SHELF));

        verify(productMapper, times(1)).update(any(), any());
    }

    @Test
    @DisplayName("S-7 不存在未命中：404「菜品不存在」，update 1 次、回读 0 次")
    void updateStatusRejectsMissingProduct() {
        when(productMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "菜品不存在",
                () -> service.updateStatus(MERCHANT_ID, PRODUCT_ID, STATUS_ON_SALE));

        verify(productMapper, times(1)).update(any(), any());
        verify(productMapper, never()).selectOne(any());
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<Product, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<Product>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(productMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<Product, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<Product>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(productMapper, times(1)).update(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private Product captureUpdatePatch() {
        ArgumentCaptor<Product> entityCaptor = ArgumentCaptor.forClass(Product.class);
        verify(productMapper, times(1)).update(entityCaptor.capture(), any());
        return entityCaptor.getValue();
    }

    private static AbstractWrapper<Product, ?, ?> detailOf(Wrapper<Product> wrapper) {
        return (AbstractWrapper<Product, ?, ?>) wrapper;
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

    private static boolean hasLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\s+(?:\\?|#\\{)",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "查询必须带 ORDER BY：" + where);
        String orderByPart = where.substring(orderByIndex + "ORDER BY".length())
                .replaceAll("(?i)\\s+LIMIT\\s+\\d+\\s*$", "");
        return Arrays.stream(orderByPart.split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static Product product(Long id, Integer status) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(MERCHANT_ID);
        product.setTitle(TITLE);
        product.setDescription("");
        product.setOriginalPrice(ORIGINAL_PRICE);
        product.setSalePrice(SALE_PRICE);
        product.setStock(100);
        product.setSoldCount(0);
        product.setStatus(status);
        product.setCreatedAt(CREATED_AT);
        return product;
    }

    private static MerchantProductService.CreateProductRequest createRequest(String title, String description,
                                                                            BigDecimal originalPrice,
                                                                            BigDecimal salePrice, Integer stock,
                                                                            Integer status) {
        return new MerchantProductService.CreateProductRequest(title, description, originalPrice, salePrice, stock,
                status);
    }

    private static MerchantProductService.UpdateProductRequest updateRequest(String title, String description,
                                                                            BigDecimal originalPrice,
                                                                            BigDecimal salePrice, Integer stock) {
        return new MerchantProductService.UpdateProductRequest(title, description, originalPrice, salePrice, stock);
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<Product> page(long current, long size, long total, List<Product> records) {
        Page<Product> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> blankKeywords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("   "));
    }

    private static Stream<Arguments> nullPriceCases() {
        return Stream.of(
                Arguments.of(ORIGINAL_PRICE, null),
                Arguments.of(null, SALE_PRICE));
    }

    private static Stream<Arguments> lenientPriceCases() {
        return Stream.of(
                Arguments.of(new BigDecimal("-1"), new BigDecimal("-2")),
                Arguments.of(new BigDecimal("100"), new BigDecimal("0.001")),
                Arguments.of(new BigDecimal("1000"), new BigDecimal("100.999")));
    }
}
