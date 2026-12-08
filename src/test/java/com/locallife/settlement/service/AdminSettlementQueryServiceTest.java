package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端结算查询服务的单元测试：筛选/排序/分页、商家名批量回填与 keyset 异步导出。
 * <p>
 * 列表与两种导出必须共用同一套筛选/排序口径；keyset 游标只在成对出现时追加，LIMIT 只来自钳制后的
 * 1..5000。这里按 20 个规格测试点锁定异常码、查询条件、分页参数与 DTO 字段。
 */
class AdminSettlementQueryServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final LocalDate PERIOD = LocalDate.of(2026, 12, 7);
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private MerchantSettlementMapper settlementMapper;
    private MerchantNameLookup merchantNameLookup;
    private AdminSettlementQueryService service;

    @BeforeAll
    static void initSettlementTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantSettlement.class);
    }

    @BeforeEach
    void setUp() {
        settlementMapper = mock(MerchantSettlementMapper.class);
        merchantNameLookup = mock(MerchantNameLookup.class);
        service = new AdminSettlementQueryService(settlementMapper, merchantNameLookup);
    }

    // --------------------------------------------------------------- adminList

    @Test
    @DisplayName("AL-1 正常无筛选：按 period_date/id 倒序、商家名回填、分页保留")
    void adminListReturnsPageWithNames() {
        MerchantSettlement first = settlement(1L, MERCHANT_ID, 0);
        MerchantSettlement second = settlement(2L, 6L, 1);
        Page<MerchantSettlement> page = page(1, 20, 100, List.of(first, second));
        when(settlementMapper.selectPage(any(), any())).thenReturn(page);
        when(merchantNameLookup.lookup(anyCollection(), any()))
                .thenReturn(Map.of(MERCHANT_ID, "商家A", 6L, "商家B"));

        PageResult<AdminSettlementQueryService.AdminSettlementRow> result =
                service.adminList(null, null, null, pageQuery("1", "20"));

        assertEquals(List.of(row(first, "商家A"), row(second, "商家B")), result.records());
        assertEquals(100L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertTrue(result.hasMore());
        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        assertTrue(where.contains("ORDER BY PERIOD_DATE DESC"));
        assertTrue(where.contains("ID DESC"));
        assertTrue(wrapper.getParamNameValuePairs().isEmpty(), "无筛选时不应有绑定参数");
        assertLookupRows(List.of(first, second));
    }

    @Test
    @DisplayName("AL-2 三个筛选都带：wrapper 同时含 merchant_id/status/period_date，空页仍回填名称")
    void adminListAppliesAllFilters() {
        Page<MerchantSettlement> page = page(1, 20, 0, List.of());
        when(settlementMapper.selectPage(any(), any())).thenReturn(page);
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        PageResult<AdminSettlementQueryService.AdminSettlementRow> result =
                service.adminList(MERCHANT_ID, 0, PERIOD, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("merchant_id"));
        assertTrue(where.contains("status"));
        assertTrue(where.contains("period_date"));
        assertEquals(3, params.size());
        assertTrue(params.containsValue(MERCHANT_ID));
        assertTrue(params.containsValue(0));
        assertTrue(params.containsValue(PERIOD));
        verify(merchantNameLookup, times(1)).lookup(anyCollection(), any());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("AL-3 非法状态：PARAM_ERROR「状态不正确」，不查库不回填")
    void adminListRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.adminList(MERCHANT_ID, status, PERIOD, pageQuery("1", "20")));

        verifyNoInteractions(settlementMapper, merchantNameLookup);
    }

    @Test
    @DisplayName("AL-4 空页：records 空、hasMore=false，仍调用一次 lookup")
    void adminListReturnsEmptyPage() {
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        PageResult<AdminSettlementQueryService.AdminSettlementRow> result =
                service.adminList(null, null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertFalse(result.hasMore());
        verify(merchantNameLookup, times(1)).lookup(anyCollection(), any());
    }

    @Test
    @DisplayName("AL-5 商家名缺失：回填「商家 #<merchantId>」，不抛异常")
    void adminListFallsBackToMerchantIdPlaceholder() {
        MerchantSettlement row = settlement(1L, MERCHANT_ID, 0);
        when(settlementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(row)));
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        PageResult<AdminSettlementQueryService.AdminSettlementRow> result =
                service.adminList(null, null, null, pageQuery("1", "20"));

        assertEquals(List.of(row(row, "商家 #5")), result.records());
    }

    @Test
    @DisplayName("AL-6 分页钳制：page=0/size=1000 → page=1/size=100，hasMore=false")
    void adminListClampsPageQuery() {
        Page<MerchantSettlement> page = page(1, 100, 50, List.of());
        when(settlementMapper.selectPage(any(), any())).thenReturn(page);
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        PageResult<AdminSettlementQueryService.AdminSettlementRow> result =
                service.adminList(null, null, null, pageQuery("0", "1000"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(settlementMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
        assertEquals(1, result.page());
        assertEquals(100, result.size());
        assertFalse(result.hasMore());
    }

    @Test
    @DisplayName("AL-7 Mapper 异常：原样传播，lookup 零交互")
    void adminListPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(settlementMapper.selectPage(any(), any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.adminList(null, null, null, pageQuery("1", "20")));

        assertSame(failure, thrown);
        verifyNoInteractions(merchantNameLookup);
    }

    // ---------------------------------------------------------- adminExportRows

    @Test
    @DisplayName("AE-1 正常全量：两行映射完整、排序一致、LIMIT 10001")
    void adminExportRowsReturnsAllRows() {
        MerchantSettlement first = settlement(1L, MERCHANT_ID, 0);
        MerchantSettlement second = settlement(2L, 6L, 1);
        when(settlementMapper.selectList(any())).thenReturn(List.of(first, second));
        when(merchantNameLookup.lookup(anyCollection(), any()))
                .thenReturn(Map.of(MERCHANT_ID, "商家A", 6L, "商家B"));

        List<AdminSettlementQueryService.AdminSettlementRow> rows =
                service.adminExportRows(null, null, null);

        assertEquals(List.of(row(first, "商家A"), row(second, "商家B")), rows);
        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectList(wrapperCaptor.capture());
        String where = detailOf(wrapperCaptor.getValue()).getSqlSegment().toUpperCase();
        assertTrue(where.contains("ORDER BY PERIOD_DATE DESC"));
        assertTrue(where.contains("ID DESC"));
        assertTrue(where.endsWith("LIMIT 10001"));
        assertLookupRows(List.of(first, second));
    }

    @Test
    @DisplayName("AE-2 筛选：wrapper 同时含三个条件与参数值")
    void adminExportRowsAppliesFilters() {
        MerchantSettlement row = settlement(1L, MERCHANT_ID, 1);
        when(settlementMapper.selectList(any())).thenReturn(List.of(row));
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of(MERCHANT_ID, "商家A"));

        List<AdminSettlementQueryService.AdminSettlementRow> rows =
                service.adminExportRows(MERCHANT_ID, 1, PERIOD);

        assertEquals(List.of(row(row, "商家A")), rows);
        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("merchant_id"));
        assertTrue(where.contains("status"));
        assertTrue(where.contains("period_date"));
        assertTrue(where.toUpperCase().endsWith("LIMIT 10001"));
        assertEquals(3, params.size());
        assertTrue(params.containsValue(MERCHANT_ID));
        assertTrue(params.containsValue(1));
        assertTrue(params.containsValue(PERIOD));
    }

    @Test
    @DisplayName("AE-3 非法状态：PARAM_ERROR「状态不正确」，不查库")
    void adminExportRowsRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.adminExportRows(MERCHANT_ID, 2, PERIOD));

        verifyNoInteractions(settlementMapper, merchantNameLookup);
    }

    @Test
    @DisplayName("AE-4 空结果：返回空列表，仍调用一次 lookup")
    void adminExportRowsReturnsEmptyList() {
        when(settlementMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        List<AdminSettlementQueryService.AdminSettlementRow> rows =
                service.adminExportRows(null, null, null);

        assertTrue(rows.isEmpty());
        verify(merchantNameLookup, times(1)).lookup(anyCollection(), any());
    }

    @Test
    @DisplayName("AE-5 商家名缺失：回填「商家 #<merchantId>」")
    void adminExportRowsFallsBackToMerchantIdPlaceholder() {
        MerchantSettlement row = settlement(1L, MERCHANT_ID, 0);
        when(settlementMapper.selectList(any())).thenReturn(List.of(row));
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        assertEquals(List.of(row(row, "商家 #5")), service.adminExportRows(null, null, null));
    }

    @Test
    @DisplayName("AE-6 超过 10000 行：BIZ_ERROR「导出数据超过 10000 条，请使用异步导出」，不回填")
    void adminExportRowsRejectsOversizedResult() {
        List<MerchantSettlement> rows = java.util.stream.IntStream.rangeClosed(1, 10001)
                .mapToObj(i -> settlement(i, MERCHANT_ID, 0))
                .toList();
        when(settlementMapper.selectList(any())).thenReturn(rows);

        assertBizError(ResultCode.BIZ_ERROR, "导出数据超过 10000 条，请使用异步导出",
                () -> service.adminExportRows(null, null, null));

        verifyNoInteractions(merchantNameLookup);
    }

    // --------------------------------------------------------- adminExportBatch

    @Test
    @DisplayName("AB-1 首页：无游标条件、LIMIT 100、商家名正常")
    void adminExportBatchFirstPage() {
        MerchantSettlement first = settlement(1L, MERCHANT_ID, 0);
        MerchantSettlement second = settlement(2L, MERCHANT_ID, 0);
        when(settlementMapper.selectList(any())).thenReturn(List.of(first, second));
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of(MERCHANT_ID, "商家A"));

        List<AdminSettlementQueryService.AdminSettlementRow> rows = service.adminExportBatch(
                exportQuery(MERCHANT_ID, 0, null, null, null, 100));

        assertEquals(List.of(row(first, "商家A"), row(second, "商家A")), rows);
        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectList(wrapperCaptor.capture());
        String where = detailOf(wrapperCaptor.getValue()).getSqlSegment().toUpperCase();
        assertTrue(where.contains("ORDER BY PERIOD_DATE DESC"));
        assertTrue(where.contains("ID DESC"));
        assertTrue(where.endsWith("LIMIT 100"));
        assertFalse(where.contains("PERIOD_DATE <"));
        assertFalse(where.contains("ID <"));
        assertLookupRows(List.of(first, second));
    }

    @ParameterizedTest(name = "limit={0} → LIMIT {1}")
    @MethodSource("limitCases")
    @DisplayName("AB-2 limit 钳制：0/-5 → 1，10000 → 5000")
    void adminExportBatchClampsLimit(int limit, int expectedLimit) {
        when(settlementMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        service.adminExportBatch(exportQuery(null, null, null, null, null, limit));

        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectList(wrapperCaptor.capture());
        assertTrue(detailOf(wrapperCaptor.getValue()).getSqlSegment().toUpperCase()
                .endsWith("LIMIT " + expectedLimit));
    }

    @Test
    @DisplayName("AB-3 完整游标：period_date < 或 (period_date = 且 id <)，LIMIT 200、无 OFFSET")
    void adminExportBatchAppliesKeysetCursor() {
        when(settlementMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());
        LocalDate beforeDate = LocalDate.of(2026, 12, 7);

        service.adminExportBatch(exportQuery(MERCHANT_ID, 0, null, beforeDate, 99L, 200));

        ArgumentCaptor<Wrapper<MerchantSettlement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<MerchantSettlement, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("PERIOD_DATE <"));
        assertTrue(where.contains("PERIOD_DATE ="));
        assertTrue(where.contains("ID <"));
        assertTrue(where.endsWith("LIMIT 200"));
        assertFalse(where.contains("OFFSET"));
        assertTrue(params.containsValue(beforeDate));
        assertTrue(params.containsValue(99L));
        String normalized = where.replaceAll("\\s+", " ").trim();
        assertTrue(Pattern.compile(
                        "\\(\\s*PERIOD_DATE\\s*=\\s*[^\\s)]+\\s+AND\\s+ID\\s*<\\s*[^\\s)]+\\s*\\)",
                        Pattern.CASE_INSENSITIVE).matcher(normalized).find(),
                "内层必须是 (period_date = ? AND id < ?)，id 不能挪到外层");
        assertTrue(Pattern.compile(
                        "\\(\\s*PERIOD_DATE\\s*<\\s*[^\\s)]+\\s+OR\\s+\\(\\s*PERIOD_DATE\\s*=\\s*[^\\s)]+\\s+AND\\s+ID\\s*<\\s*[^\\s)]+\\s*\\)\\s*\\)",
                        Pattern.CASE_INSENSITIVE).matcher(normalized).find(),
                "外层必须是 (period_date < ? OR (period_date = ? AND id < ?))");
    }

    @ParameterizedTest(name = "beforeDate={0}, beforeId={1}")
    @MethodSource("singleCursorCases")
    @DisplayName("AB-4 只给一个游标字段：PARAM_ERROR「导出游标必须同时包含日期和 id」")
    void adminExportBatchRejectsSingleCursorSide(LocalDate beforeDate, Long beforeId) {
        assertBizError(ResultCode.PARAM_ERROR, "导出游标必须同时包含日期和 id",
                () -> service.adminExportBatch(exportQuery(null, null, null, beforeDate, beforeId, 100)));

        verifyNoInteractions(settlementMapper, merchantNameLookup);
    }

    @Test
    @DisplayName("AB-5 非法状态：PARAM_ERROR「状态不正确」，不查库")
    void adminExportBatchRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.adminExportBatch(exportQuery(null, 2, null, null, null, 100)));

        verifyNoInteractions(settlementMapper, merchantNameLookup);
    }

    @Test
    @DisplayName("AB-6 空页：返回空列表，仍调用一次 lookup")
    void adminExportBatchReturnsEmptyList() {
        when(settlementMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());

        assertTrue(service.adminExportBatch(exportQuery(null, null, null, null, null, 100)).isEmpty());
        verify(merchantNameLookup, times(1)).lookup(anyCollection(), any());
    }

    @Test
    @DisplayName("AB-7 Mapper 异常：原样传播")
    void adminExportBatchPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(settlementMapper.selectList(any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.adminExportBatch(exportQuery(null, null, null, null, null, 100)));

        assertSame(failure, thrown);
    }

    @Test
    @DisplayName("AB-8 query 为 null：抛 NullPointerException，不查库不回填")
    void adminExportBatchRejectsNullQuery() {
        assertThrows(NullPointerException.class, () -> service.adminExportBatch(null));

        verifyNoInteractions(settlementMapper, merchantNameLookup);
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<MerchantSettlement, ?, ?> detailOf(Wrapper<MerchantSettlement> wrapper) {
        return (AbstractWrapper<MerchantSettlement, ?, ?>) wrapper;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Collection<MerchantSettlement>> rowsCaptor() {
        return ArgumentCaptor.forClass(Collection.class);
    }

    private void assertLookupRows(List<MerchantSettlement> expected) {
        ArgumentCaptor<Collection<MerchantSettlement>> captor = rowsCaptor();
        verify(merchantNameLookup, times(1)).lookup(captor.capture(), any());
        assertEquals(expected, List.copyOf(captor.getValue()),
                "商家名回填必须收到当前页/全量的原始 rows（同一批实例、顺序一致）");
    }

    private static MerchantSettlement settlement(long id, long merchantId, int status) {
        MerchantSettlement settlement = new MerchantSettlement();
        settlement.setId(id);
        settlement.setMerchantId(merchantId);
        settlement.setPeriodDate(PERIOD);
        settlement.setOrderCount(3);
        settlement.setGrossAmount(new BigDecimal("100.00"));
        settlement.setCommissionRate(new BigDecimal("0.10"));
        settlement.setCommissionAmount(new BigDecimal("10.00"));
        settlement.setNetAmount(new BigDecimal("90.00"));
        settlement.setStatus(status);
        settlement.setPaidAt(LocalDateTime.of(2026, 12, 8, 9, 0));
        settlement.setCreatedAt(CREATED_AT);
        return settlement;
    }

    private static AdminSettlementQueryService.AdminSettlementRow row(MerchantSettlement settlement, String name) {
        return new AdminSettlementQueryService.AdminSettlementRow(
                settlement.getId(), settlement.getMerchantId(), name, settlement.getPeriodDate(),
                settlement.getOrderCount(), settlement.getGrossAmount(), settlement.getCommissionRate(),
                settlement.getCommissionAmount(), settlement.getNetAmount(), settlement.getStatus(),
                settlement.getPaidAt(), settlement.getCreatedAt());
    }

    private static Page<MerchantSettlement> page(int current, int size, long total,
                                                 List<MerchantSettlement> records) {
        Page<MerchantSettlement> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static SettlementExportQuery exportQuery(Long merchantId, Integer status, LocalDate periodDate,
                                                      LocalDate beforePeriodDate, Long beforeId, int limit) {
        return new SettlementExportQuery(merchantId, status, periodDate, beforePeriodDate, beforeId, limit);
    }

    private static Stream<Arguments> limitCases() {
        return Stream.of(
                Arguments.of(0, 1),
                Arguments.of(-5, 1),
                Arguments.of(10000, 5000));
    }

    private static Stream<Arguments> singleCursorCases() {
        return Stream.of(
                Arguments.of(PERIOD, null),
                Arguments.of(null, 99L));
    }
}
