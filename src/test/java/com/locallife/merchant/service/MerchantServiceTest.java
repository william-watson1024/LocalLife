package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商家服务的单元测试：C 端列表（固定营业条件 + 五维筛选 + 四列关键词 + 评分排序）、分类下拉、
 * 详情与店内套餐，管理端列表（含停用）与按 id 启停。
 * <p>
 * 本类此前零覆盖。矩阵重点锁两套口径的差异：C 端 `status=1 AND open_status=1` 且关键词 OR 四列、
 * 排序 `rating DESC,id DESC`；管理端不强制状态、关键词只 OR 两列、排序 `id DESC`。
 * 另外 `hasPrivateRoom=false` 必须下推 `= 0`（筛无包间）而不是不过滤。
 */
class MerchantServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final String NAME = "老王饭店";
    private static final String CATEGORY = "美食";
    private static final String ADDRESS = "中山路1号";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private MerchantMapper merchantMapper;
    private ProductMapper productMapper;
    private MerchantService service;

    /**
     * list/adminList 构造 &lt;Merchant&gt; 的 Wrapper，products 构造 &lt;Product&gt; 的 Wrapper，
     * 两个实体都要先注册表元数据。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Merchant.class);
        TableInfoHelper.initTableInfo(assistant, Product.class);
    }

    @BeforeEach
    void setUp() {
        merchantMapper = mock(MerchantMapper.class);
        productMapper = mock(ProductMapper.class);
        service = new MerchantService(merchantMapper, productMapper);
    }

    // ------------------------------------------------------------- C 端 list

    @Test
    @DisplayName("L-1 C 端无筛选：固定 status=1 AND open_status=1，评分倒序")
    void listAppliesFixedVisibleConditions() {
        Merchant first = merchant(1, 1);
        Merchant second = merchant(2, 1);
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<Merchant> result = service.list(emptyQuery(), pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(1, conditionValue(wrapper, "status", "="));
        assertEquals(1, conditionValue(wrapper, "open_status", "="));
        assertEquals(List.of("RATING DESC", "ID DESC"), orderByColumns(where));
        for (String column : List.of("category", "avg_price", "rating", "has_private_room", "metro_distance_m")) {
            assertFalse(hasCondition(where, column), () -> "未传筛选不应出现 " + column + "：" + where);
        }
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词不应有 LIKE：" + where);
        assertEquals(2, paramsOf(wrapper).size(), () -> "只有两个固定条件：" + paramsOf(wrapper));
    }

    @ParameterizedTest(name = "hasPrivateRoom={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("L-2 五维筛选全开：false 也下推 has_private_room = 0（不是不过滤）")
    void listAppliesAllFilters(boolean hasPrivateRoom) {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        MerchantListQuery query = new MerchantListQuery(CATEGORY, null, new BigDecimal("100"),
                new BigDecimal("4"), hasPrivateRoom, 500);

        service.list(query, pageQuery("1", "20"));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(CATEGORY, conditionValue(wrapper, "category", "="));
        assertEquals(new BigDecimal("100"), conditionValue(wrapper, "avg_price", "<="));
        assertEquals(new BigDecimal("4"), conditionValue(wrapper, "rating", ">="));
        assertEquals(hasPrivateRoom ? 1 : 0, conditionValue(wrapper, "has_private_room", "="));
        assertEquals(500, conditionValue(wrapper, "metro_distance_m", "<="));
        assertTrue(hasCondition(where, "has_private_room"),
                () -> "false 必须下推条件而不是跳过：" + where);
    }

    @Test
    @DisplayName("L-3 关键词四列 OR + trim：name/category/address/tags 各绑一个 %老王%")
    void listMatchesKeywordAcrossFourColumns() {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new MerchantListQuery(null, " 老王 ", null, null, null, null), pageQuery("1", "20"));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(compact.contains("(NAMELIKE"), () -> "OR 组应以 name LIKE 开头：" + where);
        for (String column : List.of("name", "category", "address", "tags")) {
            assertTrue(hasLike(where, column), () -> "应含 " + column + " LIKE：" + where);
        }
        for (String following : List.of("ORCATEGORYLIKE", "ORADDRESSLIKE", "ORTAGSLIKE")) {
            assertTrue(compact.contains(following), () -> "四列必须以 OR 串联，缺少 " + following + "：" + where);
        }
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(4, params.values().stream().filter("%老王%"::equals).count(),
                () -> "四列各绑一个 trim 后的 %老王%：" + params);
        assertFalse(params.containsValue(" 老王 "), "不得下发未 trim 的关键词");
    }

    @ParameterizedTest(name = "keyword={0}")
    @MethodSource("blankKeywords")
    @DisplayName("L-4 空白关键词：不加 LIKE，仍只查一次")
    void listSkipsBlankKeyword(String keyword) {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new MerchantListQuery(null, keyword, null, null, null, null), pageQuery("1", "20"));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("LIKE"),
                () -> "空白关键词不应加 LIKE：" + wrapper.getSqlSegment());
    }

    @Test
    @DisplayName("L-5 关键词无长度上限：1000 字符原样下推，不抛异常")
    void listAcceptsVeryLongKeyword() {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        String keyword = "k".repeat(1000);

        service.list(new MerchantListQuery(null, keyword, null, null, null, null), pageQuery("1", "20"));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(4, params.values().stream().filter(("%" + keyword + "%")::equals).count(),
                () -> "超长关键词应原样包 % 下发（无 64 上限）：" + params.size());
    }

    @Test
    @DisplayName("L-6 空页与分页钳制：records=[]、hasMore=false、传出 Page 为 1/100")
    void listReturnsEmptyPageWithClampedPaging() {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        PageResult<Merchant> result = service.list(emptyQuery(), pageQuery("0", "1000"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(merchantMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("L-7 query 为 null：NPE（query.keyword），不查库")
    void listFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.list(null, pageQuery("1", "20")));

        verify(merchantMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-8 排序 tie-breaker：同评分靠 id 倒序，顺序固定")
    void listSortsByRatingThenId() {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(emptyQuery(), pageQuery("1", "20"));

        assertEquals(List.of("RATING DESC", "ID DESC"),
                orderByColumns(captureListWrapper().getSqlSegment()));
    }

    // -------------------------------------------------------------- categories

    @Test
    @DisplayName("A-1 分类下拉正常：原样返回 mapper 结果，顺序不变")
    void categoriesReturnsMapperResult() {
        when(merchantMapper.selectCategories()).thenReturn(List.of("美食", "咖啡"));

        List<String> categories = service.categories();

        assertEquals(List.of("美食", "咖啡"), categories);
        verify(merchantMapper, times(1)).selectCategories();
        verifyNoInteractions(productMapper);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("categoryResults")
    @DisplayName("A-2 分类空/null：空列表原样返回；null 也原样返回 null（不兜底）")
    void categoriesDoesNotFallback(List<String> mapperResult) {
        when(merchantMapper.selectCategories()).thenReturn(mapperResult);

        assertEquals(mapperResult, service.categories());
        verify(merchantMapper, times(1)).selectCategories();
    }

    // ----------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 详情正常：营业中商家返回同一实体")
    void detailReturnsVisibleMerchant() {
        Merchant merchant = merchant(1, 1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);

        Merchant result = service.detail(MERCHANT_ID);

        assertSame(merchant, result);
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
        verifyNoInteractions(productMapper);
    }

    @Test
    @DisplayName("D-2 商家不存在：NOT_FOUND「merchant not found」")
    void detailRejectsMissingMerchant() {
        when(merchantMapper.selectById(null)).thenReturn(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found", () -> service.detail(MERCHANT_ID));
        assertBizError(ResultCode.NOT_FOUND, "merchant not found", () -> service.detail(null));

        verify(merchantMapper, times(1)).selectById(null);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0})
    @DisplayName("D-3 平台停用（status=0/null）：对 C 端一律「不存在」")
    void detailRejectsDisabledMerchant(Integer status) {
        Merchant merchant = merchant(1, 1);
        merchant.setStatus(status);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found", () -> service.detail(MERCHANT_ID));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, 2})
    @DisplayName("D-4 非营业中（openStatus=0/2/null）：同样 404，不暴露账号状态")
    void detailRejectsNotOpenMerchant(Integer openStatus) {
        Merchant merchant = merchant(1, 1);
        merchant.setOpenStatus(openStatus);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found", () -> service.detail(MERCHANT_ID));
    }

    // --------------------------------------------------------------- products

    @Test
    @DisplayName("P-1 店内套餐：先校验商家可见，再按 merchant_id+status=1 按售价升序")
    void productsReturnsVisibleMerchantProducts() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1, 1));
        Product first = product(1L, "双人套餐", new BigDecimal("88.00"));
        Product second = product(2L, "单人套餐", new BigDecimal("48.00"));
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<Product> result = service.products(MERCHANT_ID, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertSame(first, result.records().get(0));
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
        ArgumentCaptor<Wrapper<Product>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(productMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<Product, ?, ?> wrapper = (AbstractWrapper<Product, ?, ?>) wrapperCaptor.getValue();
        String where = wrapper.getSqlSegment();
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        assertEquals(1, conditionValue(wrapper, "status", "="));
        assertEquals(List.of("SALE_PRICE ASC", "ID ASC"), orderByColumns(where));
    }

    @Test
    @DisplayName("P-2 商家不可见：404「merchant not found」，不查商品")
    void productsRejectsInvisibleMerchant() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0, 1));

        assertBizError(ResultCode.NOT_FOUND, "merchant not found",
                () -> service.products(MERCHANT_ID, pageQuery("1", "20")));

        verifyNoInteractions(productMapper);
    }

    @Test
    @DisplayName("P-3 商品空页：records=[]、hasMore=false，不抛异常")
    void productsReturnsEmptyPage() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1, 1));
        when(productMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<Product> result = service.products(MERCHANT_ID, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
    }

    // ---------------------------------------------------------- 管理端列表

    @Test
    @DisplayName("AL-1 后台无筛选：不强制 status/open_status，id 倒序，停用商家也在")
    void adminListDoesNotForceVisibility() {
        Merchant disabled = merchant(0, 0);
        Merchant visible = merchant(1, 1);
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(disabled, visible)));

        PageResult<Merchant> result = service.adminList(null, null, null, pageQuery("1", "20"));

        assertSame(disabled, result.records().get(0));
        assertSame(visible, result.records().get(1));
        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(hasCondition(where, "status"), () -> "后台列表不强制 status：" + where);
        assertFalse(hasCondition(where, "open_status"), () -> "后台列表不强制 open_status：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词不应有 LIKE：" + where);
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("AL-2 三条件组合：status/open_status/两列关键词同时生效，id 倒序")
    void adminListCombinesFilters() {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(" 中山 ", 0, 2, pageQuery("1", "20"));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(0, conditionValue(wrapper, "status", "="));
        assertEquals(2, conditionValue(wrapper, "open_status", "="));
        assertTrue(hasLike(where, "name"), () -> "应含 name LIKE：" + where);
        assertTrue(hasLike(where, "address"), () -> "应含 address LIKE：" + where);
        assertFalse(hasLike(where, "category"), () -> "后台关键词不匹配 category：" + where);
        assertFalse(hasLike(where, "tags"), () -> "后台关键词不匹配 tags：" + where);
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(compact.contains("(NAMELIKE") && compact.contains("ORADDRESSLIKE"),
                () -> "两列应在同一括号内 OR：" + where);
        assertEquals(2, paramsOf(wrapper).values().stream().filter("%中山%"::equals).count());
        assertEquals(List.of("ID DESC"), orderByColumns(where));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("AL-3 非法 status：PARAM_ERROR「状态不正确」，不查库")
    void adminListRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.adminList(null, status, null, pageQuery("1", "20")));

        verifyNoInteractions(merchantMapper);
    }

    @ParameterizedTest(name = "openStatus={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("AL-4 非法 openStatus：PARAM_ERROR「营业状态不正确」，不查库")
    void adminListRejectsInvalidOpenStatus(int openStatus) {
        assertBizError(ResultCode.PARAM_ERROR, "营业状态不正确",
                () -> service.adminList(null, null, openStatus, pageQuery("1", "20")));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("AL-5 校验顺序：status 先于 openStatus")
    void adminListValidatesStatusFirst() {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.adminList(null, 2, 9, pageQuery("1", "20")));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("AL-6 空页：records=[]、hasMore=false")
    void adminListReturnsEmptyPage() {
        when(merchantMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<Merchant> result = service.adminList(null, null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("AL-6b query 为 null：NPE，不查库")
    void adminListFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.adminList(null, null, null, null));

        verify(merchantMapper, never()).selectPage(any(), any());
    }

    // ------------------------------------------------------ 管理端启停

    @Test
    @DisplayName("AU-1 停用商家（1→0）：patch 只带 status=0，WHERE id=5")
    void adminUpdateStatusDisablesMerchant() {
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0, 1));

        Merchant result = service.adminUpdateStatus(MERCHANT_ID, 0);

        assertEquals(Integer.valueOf(0), result.getStatus());
        Merchant patch = captureUpdatePatch();
        assertEquals(Integer.valueOf(0), patch.getStatus());
        assertNull(patch.getId(), "id 只能出现在 WHERE");
        assertNull(patch.getName());
        assertNull(patch.getOpenStatus());
        AbstractWrapper<Merchant, ?, ?> wrapper = captureUpdateWrapper();
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "id", "="));
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
    }

    @Test
    @DisplayName("AU-2 启用商家（0→1）：patch 带 status=1")
    void adminUpdateStatusEnablesMerchant() {
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1, 1));

        Merchant result = service.adminUpdateStatus(MERCHANT_ID, 1);

        assertEquals(Integer.valueOf(1), result.getStatus());
        assertEquals(Integer.valueOf(1), captureUpdatePatch().getStatus());
    }

    @Test
    @DisplayName("AU-3 影响 0 行：NOT_FOUND「商家不存在」，不回读")
    void adminUpdateStatusRejectsMissingMerchant() {
        when(merchantMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.adminUpdateStatus(MERCHANT_ID, 0));

        verify(merchantMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("AU-4 回读为 null：NOT_FOUND「商家不存在」，update 已执行")
    void adminUpdateStatusRejectsDeletedAfterUpdate() {
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.adminUpdateStatus(MERCHANT_ID, 0));

        verify(merchantMapper, times(1)).update(any(), any());
    }

    @Test
    @DisplayName("AU-5 同值更新影响 0 行：按源码现状报 404「商家不存在」（Connector/J 默认返回匹配行数，生产不误报）")
    void adminUpdateStatusTreatsZeroAffectedAsMissing() {
        when(merchantMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.adminUpdateStatus(MERCHANT_ID, 0));

        verify(merchantMapper, times(1)).update(any(), any());
        verify(merchantMapper, never()).selectById(any());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, 99})
    @DisplayName("AU-6 服务层不校验值域：2/99 直接 SET 并返回回读行（DTO 才拦）")
    void adminUpdateStatusWritesAnyValue(int status) {
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(status, 1));

        Merchant result = service.adminUpdateStatus(MERCHANT_ID, status);

        assertEquals(Integer.valueOf(status), result.getStatus());
        assertEquals(Integer.valueOf(status), captureUpdatePatch().getStatus());
    }

    @Test
    @DisplayName("AU-7 id 为 null：WHERE id = null 影响 0 行 → 404，不 NPE")
    void adminUpdateStatusToleratesNullId() {
        when(merchantMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.adminUpdateStatus(null, 0));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureUpdateWrapper();
        assertTrue(hasCondition(wrapper.getSqlSegment(), "id"),
                () -> "仍应拼 id 条件：" + wrapper.getSqlSegment());
        assertTrue(paramsOf(wrapper).containsValue(null), () -> "id 应绑定 null：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("PA-1 待审核列表：audit_status = ?(0) 且 id 倒序")
    void pendingAuditFiltersPendingStatus() {
        when(merchantMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(merchant(Merchant.AUDIT_PENDING, 1))));

        PageResult<Merchant> result = service.pendingAudit(pageQuery("1", "20"));

        AbstractWrapper<Merchant, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(0, conditionValue(wrapper, "audit_status", "="));
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        assertEquals(1L, result.total());
        assertEquals(1, paramsOf(wrapper).size(), () -> "只绑定 audit_status：" + paramsOf(wrapper));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<Merchant, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<Merchant>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<Merchant, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<Merchant>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantMapper, times(1)).update(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private Merchant captureUpdatePatch() {
        ArgumentCaptor<Merchant> entityCaptor = ArgumentCaptor.forClass(Merchant.class);
        verify(merchantMapper, times(1)).update(entityCaptor.capture(), any());
        return entityCaptor.getValue();
    }

    private static AbstractWrapper<Merchant, ?, ?> detailOf(Wrapper<Merchant> wrapper) {
        return (AbstractWrapper<Merchant, ?, ?>) wrapper;
    }

    /**
     * 从 WHERE 片段里取出「某列 比较符 占位符」绑定的值，精确定位到该条件而不是靠值搜索。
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

    private static Merchant merchant(Integer status, Integer openStatus) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setName(NAME);
        merchant.setCategory(CATEGORY);
        merchant.setAddress(ADDRESS);
        merchant.setPhone("13800000000");
        merchant.setBusinessHours("10:00-22:00");
        merchant.setTags("家常菜,包间");
        merchant.setStatus(status);
        merchant.setOpenStatus(openStatus);
        merchant.setRating(new BigDecimal("4.5"));
        merchant.setAvgPrice(new BigDecimal("80"));
        merchant.setHasPrivateRoom(1);
        merchant.setMetroDistanceM(300);
        merchant.setCreatedAt(CREATED_AT);
        return merchant;
    }

    private static Product product(Long id, String title, BigDecimal salePrice) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(MERCHANT_ID);
        product.setTitle(title);
        product.setOriginalPrice(salePrice);
        product.setSalePrice(salePrice);
        product.setStatus(1);
        product.setCreatedAt(CREATED_AT);
        return product;
    }

    private static MerchantListQuery emptyQuery() {
        return new MerchantListQuery(null, null, null, null, null, null);
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static <T> Page<T> page(long current, long size, long total, List<T> records) {
        Page<T> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> blankKeywords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("   "));
    }

    private static Stream<Arguments> categoryResults() {
        return Stream.of(
                Arguments.of(List.of()),
                Arguments.of((List<String>) null));
    }
}
