package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.support.AdminOrderDetailAssembler;
import com.locallife.admin.support.AdminOrderRowAssembler;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.order.readmodel.AdminOrderIndexMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * 管理端订单服务的单元测试：索引查询条件、关键词/日期/状态校验、分页与详情装配委托。
 * <p>
 * 服务本身只做查询编排，真正的字段组装在装配器；因此这里重点锁定 wrapper 的过滤/排序/日期区间、
 * 分页参数、异常码与装配器收到的同一 Page/row。
 */
class AdminOrderServiceTest {

    private static final String ORDER_NO = "NO";
    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 7);

    private AdminOrderIndexMapper adminOrderIndexMapper;
    private AdminOrderRowAssembler rowAssembler;
    private AdminOrderDetailAssembler detailAssembler;
    private AdminOrderService service;

    @BeforeAll
    static void initOrderIndexTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                AdminOrderIndex.class);
    }

    @BeforeEach
    void setUp() {
        adminOrderIndexMapper = mock(AdminOrderIndexMapper.class);
        rowAssembler = mock(AdminOrderRowAssembler.class);
        detailAssembler = mock(AdminOrderDetailAssembler.class);
        service = new AdminOrderService(adminOrderIndexMapper, rowAssembler, detailAssembler);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 无筛选：wrapper 无条件、三级排序，assembler 收到同一 Page")
    void listWithoutFilters() {
        Page<AdminOrderIndex> page = page(1, 20, 100, 1);
        when(adminOrderIndexMapper.selectPage(any(), any())).thenReturn(page);
        PageResult<AdminOrderService.AdminOrderRow> expected = pageResult(100, 1, 20, true);
        when(rowAssembler.assemble(page)).thenReturn(expected);

        PageResult<AdminOrderService.AdminOrderRow> result =
                service.list(query(null, null, null, null, null, null), pageQuery("1", "20"));

        assertSame(expected, result);
        ArgumentCaptor<Wrapper<AdminOrderIndex>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminOrderIndexMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<AdminOrderIndex, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        assertTrue(where.contains("ORDER BY PAID_AT DESC"));
        assertTrue(where.contains("CREATED_AT DESC"));
        assertTrue(where.contains("ORDER_NO DESC"));
        int paidAt = where.indexOf("PAID_AT DESC");
        int createdAt = where.indexOf("CREATED_AT DESC");
        int orderNo = where.indexOf("ORDER_NO DESC");
        assertTrue(paidAt >= 0 && paidAt < createdAt && createdAt < orderNo,
                "排序键顺序必须是 paid_at DESC → created_at DESC → order_no DESC");
        assertTrue(wrapper.getParamNameValuePairs().isEmpty());
        ArgumentCaptor<IPage<AdminOrderIndex>> pageCaptor = ArgumentCaptor.forClass(IPage.class);
        verify(rowAssembler, times(1)).assemble(pageCaptor.capture());
        assertSame(page, pageCaptor.getValue());
    }

    @Test
    @DisplayName("L-2 三个精确筛选：merchant_id/order_status/refund_status 与参数值")
    void listAppliesExactFilters() {
        Page<AdminOrderIndex> page = page(1, 20, 0, 0);
        stubPageAndAssembler(page);

        service.list(query(5L, 20, 1, null, null, null), pageQuery("1", "20"));

        AbstractWrapper<AdminOrderIndex, ?, ?> wrapper = capturedWrapper();
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("merchant_id"));
        assertTrue(where.contains("order_status"));
        assertTrue(where.contains("refund_status"));
        assertEquals(3, params.size());
        assertTrue(params.containsValue(5L));
        assertTrue(params.containsValue(20));
        assertTrue(params.containsValue(1));
    }

    @Test
    @DisplayName("L-3 关键词 trim：order_no/product_title 两列 LIKE 分组，无状态条件")
    void listAppliesTrimmedKeyword() {
        Page<AdminOrderIndex> page = page(1, 20, 0, 0);
        stubPageAndAssembler(page);

        service.list(query(null, null, null, " 券 ", null, null), pageQuery("1", "20"));

        AbstractWrapper<AdminOrderIndex, ?, ?> wrapper = capturedWrapper();
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("ORDER_NO LIKE"));
        assertTrue(where.contains("PRODUCT_TITLE LIKE"));
        assertTrue(where.contains(" OR "));
        assertFalse(where.contains("STATUS"));
        assertTrue(params.values().stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .anyMatch(value -> value.contains("券") && value.equals(value.trim())));
        assertFalse(params.containsValue(" 券 "));
    }

    @Test
    @DisplayName("L-4 日期闭区间：paid_at >= from 00:00 且 paid_at < to+1 00:00")
    void listAppliesPaidAtRange() {
        Page<AdminOrderIndex> page = page(1, 20, 0, 0);
        stubPageAndAssembler(page);

        service.list(query(null, null, null, null, FROM, TO), pageQuery("1", "20"));

        AbstractWrapper<AdminOrderIndex, ?, ?> wrapper = capturedWrapper();
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("PAID_AT >="));
        assertTrue(where.contains("PAID_AT <"));
        assertTrue(params.containsValue(FROM.atStartOfDay()));
        assertTrue(params.containsValue(TO.plusDays(1).atStartOfDay()));
    }

    @Test
    @DisplayName("L-5 日期反转拒绝、同日允许")
    void listHandlesDateOrder() {
        assertBizError(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期",
                () -> service.list(query(null, null, null, null, TO, FROM), pageQuery("1", "20")));
        verifyNoInteractions(adminOrderIndexMapper, rowAssembler);

        Page<AdminOrderIndex> page = page(1, 20, 0, 0);
        stubPageAndAssembler(page);
        service.list(query(null, null, null, null, TO, TO), pageQuery("1", "20"));
        AbstractWrapper<AdminOrderIndex, ?, ?> wrapper = capturedWrapper();
        assertTrue(wrapper.getSqlSegment().toUpperCase().contains("PAID_AT >="));
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(params.containsValue(TO.atStartOfDay()));
        assertTrue(params.containsValue(TO.plusDays(1).atStartOfDay()));
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("invalidStatusQueries")
    @DisplayName("L-6 状态非法：PARAM_ERROR 对应文案，不查库")
    void listRejectsInvalidStatus(AdminOrderQuery query, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.list(query, pageQuery("1", "20")));

        verifyNoInteractions(adminOrderIndexMapper, rowAssembler);
    }

    @Test
    @DisplayName("L-7 关键词超过 64：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list(query(null, null, null, "k".repeat(65), null, null), pageQuery("1", "20")));

        verifyNoInteractions(adminOrderIndexMapper, rowAssembler);
    }

    @Test
    @DisplayName("L-8 Mapper 异常原样传播；page=null 抛 NPE 且不调装配器")
    void listHandlesMapperFailureAndNullPage() {
        RuntimeException failure = new RuntimeException("db down");
        when(adminOrderIndexMapper.selectPage(any(), any())).thenThrow(failure);
        AdminOrderQuery valid = query(null, null, null, null, null, null);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.list(valid, pageQuery("1", "20")));
        assertSame(failure, thrown);

        assertThrows(NullPointerException.class, () -> service.list(valid, null));
        verifyNoInteractions(rowAssembler);
    }

    // ----------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 详情存在：返回装配器结果，装配器收到同一 row")
    void detailReturnsAssembledDetail() {
        AdminOrderIndex index = index(ORDER_NO);
        when(adminOrderIndexMapper.selectById(ORDER_NO)).thenReturn(index);
        AdminOrderService.AdminOrderDetail detail = detail();
        when(detailAssembler.assemble(index)).thenReturn(detail);

        AdminOrderService.AdminOrderDetail result = service.detail(ORDER_NO);

        assertSame(detail, result);
        ArgumentCaptor<AdminOrderIndex> rowCaptor = ArgumentCaptor.forClass(AdminOrderIndex.class);
        verify(detailAssembler, times(1)).assemble(rowCaptor.capture());
        assertSame(index, rowCaptor.getValue());
    }

    @Test
    @DisplayName("D-2 索引不存在：NOT_FOUND「订单不存在」，不调装配器")
    void detailRejectsMissingIndex() {
        when(adminOrderIndexMapper.selectById(ORDER_NO)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(ORDER_NO));

        verifyNoInteractions(detailAssembler);
    }

    @Test
    @DisplayName("D-3 orderNo 为 null：selectById(null) 返回 null → 404，不调装配器")
    void detailRejectsNullOrderNo() {
        when(adminOrderIndexMapper.selectById((String) null)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(null));

        verifyNoInteractions(detailAssembler);
    }

    @Test
    @DisplayName("D-4 装配器异常：原样抛出")
    void detailPropagatesAssemblerFailure() {
        AdminOrderIndex index = index(ORDER_NO);
        RuntimeException failure = new RuntimeException("assemble down");
        when(adminOrderIndexMapper.selectById(ORDER_NO)).thenReturn(index);
        when(detailAssembler.assemble(index)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.detail(ORDER_NO));

        assertSame(failure, thrown);
    }

    // ---------------------------------------------------------------- helpers

    private void stubPageAndAssembler(Page<AdminOrderIndex> page) {
        when(adminOrderIndexMapper.selectPage(any(), any())).thenReturn(page);
        when(rowAssembler.assemble(any())).thenReturn(pageResult(0, 1, 20, false));
    }

    private AbstractWrapper<AdminOrderIndex, ?, ?> capturedWrapper() {
        ArgumentCaptor<Wrapper<AdminOrderIndex>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminOrderIndexMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<AdminOrderIndex, ?, ?> detailOf(Wrapper<AdminOrderIndex> wrapper) {
        return (AbstractWrapper<AdminOrderIndex, ?, ?>) wrapper;
    }

    private static AdminOrderQuery query(Long merchantId, Integer status, Integer refundStatus,
                                          String keyword, LocalDate from, LocalDate to) {
        return new AdminOrderQuery(merchantId, status, refundStatus, keyword, from, to);
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<AdminOrderIndex> page(int current, int size, long total, int recordCount) {
        Page<AdminOrderIndex> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(java.util.stream.IntStream.range(0, recordCount)
                .mapToObj(i -> index("NO" + i))
                .toList());
        return page;
    }

    private static PageResult<AdminOrderService.AdminOrderRow> pageResult(long total, int page, int size,
                                                                          boolean hasMore) {
        return new PageResult<>(List.of(), total, page, size, hasMore);
    }

    private static AdminOrderIndex index(String orderNo) {
        AdminOrderIndex index = new AdminOrderIndex();
        index.setOrderNo(orderNo);
        index.setMerchantId(5L);
        index.setUserId(7L);
        index.setProductTitle("商品");
        index.setQuantity(1);
        index.setPayAmount(new BigDecimal("100.00"));
        index.setOrderStatus(20);
        index.setPaidAt(LocalDateTime.of(2026, 12, 7, 10, 0));
        return index;
    }

    private static AdminOrderService.AdminOrderDetail detail() {
        return new AdminOrderService.AdminOrderDetail(ORDER_NO, 5L, "商家", 7L, "用户", "138****8000",
                "商品", 1, null, null, new BigDecimal("100.00"), 20, null, null,
                LocalDateTime.of(2026, 12, 7, 10, 0), null, null, List.of());
    }

    private static Stream<Arguments> invalidStatusQueries() {
        return Stream.of(
                Arguments.of(query(null, 99, null, null, null, null), "订单状态不正确"),
                Arguments.of(query(null, null, 9, null, null, null), "退款状态不正确"));
    }
}
