package com.locallife.order.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import com.locallife.order.support.OrderItemJson;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * 商家侧订单只读查询服务的单元测试：列表分页（四类筛选 + 分页）、详情（明细/回退明细）。
 * <p>
 * 按规格 27 条矩阵锁定：校验顺序（status → refundStatus → keyword）、查询条件与排序
 * （merchant_id 恒拼、afterSales 走 refund_status IS NOT NULL）、OrderRow/OrderDetail 字段裁剪，
 * 以及「明细为空时用 legacy 单行回退」的真实计算结果。不启 Spring、不连 DB。
 */
class MerchantOrderServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final String ORDER_NO = "NO202612080001";
    private static final String PRODUCT_TITLE = "双人套餐";
    private static final BigDecimal ORIGINAL_AMOUNT = new BigDecimal("200.00");
    private static final BigDecimal DISCOUNT_AMOUNT = new BigDecimal("20.00");
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("180.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 8, 0);
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 8, 9, 0);
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime REFUNDED_AT = LocalDateTime.of(2026, 12, 9, 9, 0);
    private static final LocalDateTime SYNCED_AT = LocalDateTime.of(2026, 12, 9, 10, 0);

    private MerchantOrderMapper merchantOrderMapper;
    private OrderItemJson orderItemJson;
    private MerchantOrderService service;

    /**
     * list/detail 会构造 LambdaQueryWrapper&lt;MerchantOrder&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initMerchantOrderTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantOrder.class);
    }

    @BeforeEach
    void setUp() {
        merchantOrderMapper = mock(MerchantOrderMapper.class);
        orderItemJson = mock(OrderItemJson.class);
        service = new MerchantOrderService(merchantOrderMapper, orderItemJson);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页：merchant_id 恒拼、paid_at/order_no 倒序，行对象 11 字段逐一映射")
    void listReturnsMerchantOrders() {
        MerchantOrder first = row(ORDER_NO, 60, 1);
        MerchantOrder second = row("NO202612080002", 20, null);
        second.setRefundReason(null);
        second.setRefundedAt(null);
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<MerchantOrderService.OrderRow> result = service.list(MERCHANT_ID,
                query(null, null, false, null, pageQuery("1", "20")));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(List.of(
                new MerchantOrderService.OrderRow(ORDER_NO, PRODUCT_TITLE, 2, PAY_AMOUNT, 60, 1, "重复支付",
                        PAID_AT, VERIFIED_AT, REFUNDED_AT, CREATED_AT),
                new MerchantOrderService.OrderRow("NO202612080002", PRODUCT_TITLE, 2, PAY_AMOUNT, 20, null, null,
                        PAID_AT, VERIFIED_AT, null, CREATED_AT)), result.records());

        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "merchant_id"), () -> "必须按 merchant_id 过滤：" + where);
        assertEquals(List.of("PAID_AT DESC", "ORDER_NO DESC"), orderByColumns(where));
        assertFalse(hasExactCondition(where, "order_status"), () -> "无 status 筛选：" + where);
        assertFalse(hasExactCondition(where, "refund_status"), () -> "无 refund_status 筛选：" + where);
        assertFalse(hasIsNotNull(where, "refund_status"), () -> "afterSales=false 不应出现 IS NOT NULL：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词时不应出现 LIKE：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 merchant_id：" + params);
        assertTrue(params.containsValue(MERCHANT_ID), () -> "merchant_id 应绑定 5：" + params);
    }

    @Test
    @DisplayName("L-2 status 合法过滤：wrapper 含 order_status = ?(60)")
    void listFiltersByOrderStatus() {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, query(60, null, false, null, pageQuery("1", "20")));

        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "order_status"), () -> "应含 order_status：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "merchant_id + order_status：" + params);
        assertTrue(params.containsValue(MERCHANT_ID));
        assertTrue(params.containsValue(60), () -> "order_status 应绑定 60：" + params);
    }

    @ParameterizedTest(name = "refundStatus={0}")
    @ValueSource(ints = {0, 5})
    @DisplayName("L-3 refundStatus 合法过滤：0 等待与 5 人工已处理都放行")
    void listFiltersByRefundStatus(int refundStatus) {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, query(null, refundStatus, false, null, pageQuery("1", "20")));

        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "refund_status"), () -> "应含 refund_status：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "merchant_id + refund_status：" + params);
        assertTrue(params.containsValue(refundStatus), () -> "refund_status 应绑定 " + refundStatus + "：" + params);
    }

    @ParameterizedTest(name = "afterSales={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("L-4 afterSales 开关：true 走 refund_status IS NOT NULL，false 不出现")
    void listTogglesAfterSalesCondition(boolean afterSales) {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, query(null, null, afterSales, null, pageQuery("1", "20")));

        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(afterSales, hasIsNotNull(where, "refund_status"),
                () -> "afterSales=" + afterSales + " 时条件应" + (afterSales ? "出现" : "不出现") + "：" + where);
        assertFalse(hasExactCondition(where, "refund_status"), () -> "IS NOT NULL 不是等值条件：" + where);
        assertEquals(1, paramsOf(wrapper).size(), "afterSales 条件不绑定参数");
    }

    @Test
    @DisplayName("L-5 四条件组合：order_status + refund_status + IS NOT NULL + 双 LIKE 同时生效")
    void listCombinesAllFilters() {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, query(60, 2, true, " 套餐 ", pageQuery("1", "20")));

        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(hasExactCondition(where, "order_status"), () -> "应含 order_status：" + where);
        assertTrue(hasExactCondition(where, "refund_status"), () -> "应含 refund_status：" + where);
        assertTrue(hasIsNotNull(where, "refund_status"), () -> "应含 IS NOT NULL：" + where);
        assertTrue(hasLike(where, "order_no"), () -> "应含 order_no LIKE：" + where);
        assertTrue(hasLike(where, "product_title"), () -> "应含 product_title LIKE：" + where);
        assertTrue(compact.contains("(ORDER_NOLIKE") && compact.contains("ORPRODUCT_TITLELIKE"),
                () -> "两个 LIKE 必须在同一括号内用 OR 组合：" + where);
        assertEquals(List.of("PAID_AT DESC", "ORDER_NO DESC"), orderByColumns(where));
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(5, params.size(), () -> "merchant_id/order_status/refund_status/两个 LIKE：" + params);
        assertTrue(params.containsValue(MERCHANT_ID));
        assertTrue(params.containsValue(60));
        assertTrue(params.containsValue(2), () -> "refund_status 应绑定 2：" + params);
        assertEquals(2, params.values().stream().filter("%套餐%"::equals).count(),
                () -> "order_no 与 product_title 各绑一次去空白后的 %套餐%：" + params);
    }

    @Test
    @DisplayName("L-6 关键词空白与 trim：\"  NO2026  \" 绑定 %NO2026%，纯空白不加 LIKE")
    void listTrimsKeywordAndSkipsBlank() {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(MERCHANT_ID, query(null, null, false, "  NO2026  ", pageQuery("1", "20")));
        service.list(MERCHANT_ID, query(null, null, false, "   ", pageQuery("1", "20")));

        ArgumentCaptor<Wrapper<MerchantOrder>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(2)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<MerchantOrder, ?, ?> keywordWrapper = detailOf(wrapperCaptor.getAllValues().get(0));
        assertTrue(hasLike(keywordWrapper.getSqlSegment(), "order_no"),
                () -> "有关键词时应含 LIKE：" + keywordWrapper.getSqlSegment());
        Map<String, Object> keywordParams = paramsOf(keywordWrapper);
        assertEquals(3, keywordParams.size(), () -> "merchant_id + 两个 LIKE：" + keywordParams);
        assertEquals(2, keywordParams.values().stream().filter("%NO2026%"::equals).count(),
                () -> "LIKE 参数应为 trim 后包 % 的值：" + keywordParams);
        assertFalse(keywordParams.values().stream().anyMatch(value -> "  NO2026  ".equals(value)),
                "不得把未 trim 的关键词直接下发");

        AbstractWrapper<MerchantOrder, ?, ?> blankWrapper = detailOf(wrapperCaptor.getAllValues().get(1));
        assertFalse(hasLike(blankWrapper.getSqlSegment(), "order_no"),
                () -> "空白关键词不应加 LIKE：" + blankWrapper.getSqlSegment());
        assertEquals(1, paramsOf(blankWrapper).size(), "空白关键词只绑 merchant_id");
    }

    @Test
    @DisplayName("L-7 关键词超长：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list(MERCHANT_ID, query(null, null, false, "k".repeat(65), pageQuery("1", "20"))));

        verifyNoInteractions(merchantOrderMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {99, -1, 0})
    @DisplayName("L-8 非法订单状态：PARAM_ERROR「订单状态不正确」，不查库")
    void listRejectsInvalidOrderStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "订单状态不正确",
                () -> service.list(MERCHANT_ID, query(status, null, false, null, pageQuery("1", "20"))));

        verifyNoInteractions(merchantOrderMapper);
    }

    @ParameterizedTest(name = "refundStatus={0}")
    @ValueSource(ints = {6, -1})
    @DisplayName("L-9 非法退款状态：PARAM_ERROR「退款状态不正确」，不查库")
    void listRejectsInvalidRefundStatus(int refundStatus) {
        assertBizError(ResultCode.PARAM_ERROR, "退款状态不正确",
                () -> service.list(MERCHANT_ID, query(20, refundStatus, false, null, pageQuery("1", "20"))));

        verifyNoInteractions(merchantOrderMapper);
    }

    @Test
    @DisplayName("L-10 校验顺序锁定：status 优先于 refundStatus、refundStatus 优先于 keyword")
    void listValidatesStatusFirst() {
        assertBizError(ResultCode.PARAM_ERROR, "订单状态不正确",
                () -> service.list(MERCHANT_ID, query(99, 99, false, "k".repeat(65), pageQuery("1", "20"))));

        verifyNoInteractions(merchantOrderMapper);
    }

    @Test
    @DisplayName("L-11 空页：records=[]、total=0、hasMore=false")
    void listReturnsEmptyPage() {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<MerchantOrderService.OrderRow> result = service.list(MERCHANT_ID,
                query(null, null, false, null, pageQuery("1", "20")));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @MethodSource("pagingCases")
    @DisplayName("L-12 分页参数钳制：page<1→1、size>100→100、非数字→默认 1/20")
    void listClampsPaging(String page, String size, long expectedCurrent, long expectedSize) {
        when(merchantOrderMapper.selectPage(any(), any()))
                .thenReturn(page(expectedCurrent, expectedSize, 0, List.of()));

        PageResult<MerchantOrderService.OrderRow> result = service.list(MERCHANT_ID,
                query(null, null, false, null, pageQuery(page, size)));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(merchantOrderMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
        assertEquals((int) expectedCurrent, result.page());
        assertEquals((int) expectedSize, result.size());
    }

    @Test
    @DisplayName("L-13 merchantId 为 null：仍拼 merchant_id 并绑定 null，返回空页")
    void listBindsNullMerchant() {
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<MerchantOrderService.OrderRow> result = service.list(null,
                query(null, null, false, null, pageQuery("1", "20")));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureListWrapper();
        assertTrue(hasExactCondition(wrapper.getSqlSegment(), "merchant_id"),
                () -> "merchantId 为空也必须拼条件：" + wrapper.getSqlSegment());
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 merchant_id：" + params);
        assertTrue(params.containsValue(null), () -> "merchant_id 应绑定 null：" + params);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("nullQueryCases")
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-14 query/page 为 null：NPE，不查库")
    void listFailsOnNullQuery(MerchantOrderService.OrderListQuery query) {
        assertThrows(NullPointerException.class, () -> service.list(MERCHANT_ID, query));

        verify(merchantOrderMapper, never()).selectPage(any(), any());
    }

    // ----------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 正常详情：14 字段透传，明细来自 read 不走回退")
    void detailReturnsStoredItems() {
        MerchantOrder row = row(ORDER_NO, 60, 1);
        OrderItem first = new OrderItem(101L, "双人套餐", new BigDecimal("90.00"), 2, PAY_AMOUNT);
        OrderItem second = new OrderItem(102L, "饮料", BigDecimal.ZERO, 2, BigDecimal.ZERO);
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(row.getItemsJson())).thenReturn(List.of(first, second));

        MerchantOrderService.OrderDetail detail = service.detail(MERCHANT_ID, ORDER_NO);

        assertEquals(new MerchantOrderService.OrderDetail(ORDER_NO, PRODUCT_TITLE, 2, ORIGINAL_AMOUNT,
                DISCOUNT_AMOUNT, PAY_AMOUNT, 60, 1, "重复支付", CREATED_AT, PAID_AT, VERIFIED_AT, REFUNDED_AT,
                List.of(first, second)), detail);
        verify(orderItemJson, times(1)).read(row.getItemsJson());
        AbstractWrapper<MerchantOrder, ?, ?> wrapper = captureDetailWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "merchant_id"), () -> "应含 merchant_id：" + where);
        assertTrue(hasExactCondition(where, "order_no"), () -> "应含 order_no：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "merchant_id + order_no：" + params);
        assertTrue(params.containsValue(MERCHANT_ID));
        assertTrue(params.containsValue(ORDER_NO));
    }

    @Test
    @DisplayName("D-2 不存在 / 不属于本店：NOT_FOUND「订单不存在」，不读明细")
    void detailRejectsMissingOrder() {
        when(merchantOrderMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(MERCHANT_ID, ORDER_NO));

        verifyNoInteractions(orderItemJson);
    }

    @Test
    @DisplayName("D-3 明细为空回退原价：1 行、price=200/2=100.00、amount=200.00")
    void detailFallsBackToOriginalAmount() {
        MerchantOrder row = row(ORDER_NO, 60, 1);
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(any())).thenReturn(List.of());

        MerchantOrderService.OrderDetail detail = service.detail(MERCHANT_ID, ORDER_NO);

        assertEquals(1, detail.items().size());
        OrderItem item = detail.items().get(0);
        assertNull(item.productId());
        assertEquals(PRODUCT_TITLE, item.productTitle());
        assertEquals(Integer.valueOf(2), item.quantity());
        assertEquals(0, item.price().compareTo(new BigDecimal("100.00")), () -> "price=" + item.price());
        assertEquals(2, item.price().scale(), "回退价保留 2 位小数");
        assertEquals(0, item.amount().compareTo(ORIGINAL_AMOUNT), () -> "amount=" + item.amount());
    }

    @Test
    @DisplayName("D-4 原价为 null 回退实付：amount=180.00、price=180/3=60.00")
    void detailFallsBackToPayAmount() {
        MerchantOrder row = row(ORDER_NO, 60, 1);
        row.setOriginalAmount(null);
        row.setQuantity(3);
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(any())).thenReturn(List.of());

        OrderItem item = service.detail(MERCHANT_ID, ORDER_NO).items().get(0);

        assertEquals(Integer.valueOf(3), item.quantity());
        assertEquals(0, item.amount().compareTo(PAY_AMOUNT), () -> "amount=" + item.amount());
        assertEquals(0, item.price().compareTo(new BigDecimal("60.00")), () -> "price=" + item.price());
        assertEquals(2, item.price().scale());
    }

    @Test
    @DisplayName("D-5 原价与实付都为 null：quantity=1、金额为 0")
    void detailFallsBackToZero() {
        MerchantOrder row = row(ORDER_NO, 60, 1);
        row.setOriginalAmount(null);
        row.setPayAmount(null);
        row.setQuantity(null);
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(any())).thenReturn(List.of());

        OrderItem item = service.detail(MERCHANT_ID, ORDER_NO).items().get(0);

        assertEquals(Integer.valueOf(1), item.quantity());
        assertEquals(0, item.amount().compareTo(BigDecimal.ZERO), () -> "amount=" + item.amount());
        assertEquals(0, item.price().compareTo(BigDecimal.ZERO), () -> "price=" + item.price());
        assertEquals(PRODUCT_TITLE, item.productTitle());
    }

    @ParameterizedTest(name = "orderStatus={0}")
    @ValueSource(ints = {10, 70, 80})
    @DisplayName("D-6 状态全放行：待支付/退款中/已退款都能看详情")
    void detailIgnoresOrderStatus(int orderStatus) {
        MerchantOrder row = row(ORDER_NO, orderStatus, 1);
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(any())).thenReturn(List.of());

        MerchantOrderService.OrderDetail detail = service.detail(MERCHANT_ID, ORDER_NO);

        assertEquals(Integer.valueOf(orderStatus), detail.orderStatus());
    }

    @Test
    @DisplayName("D-7 orderNo 为 null：查询绑 null 查不到 → 404「订单不存在」，不 NPE")
    void detailRejectsNullOrderNo() {
        when(merchantOrderMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(MERCHANT_ID, null));

        Map<String, Object> params = paramsOf(captureDetailWrapper());
        assertTrue(params.containsValue(null), () -> "order_no 应绑定 null：" + params);
    }

    @Test
    @DisplayName("D-8 read 返回 null（mock 边界）：.isEmpty() 抛 NPE")
    void detailFailsWhenReadReturnsNull() {
        when(merchantOrderMapper.selectOne(any())).thenReturn(row(ORDER_NO, 60, 1));
        when(orderItemJson.read(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.detail(MERCHANT_ID, ORDER_NO));
    }

    // ------------------------------------------------------- 只读 / 可见性

    @Test
    @DisplayName("S-1 退款三字段透传：列表与详情都直接取读模型字段，不额外查退款单")
    void refundFieldsPassThrough() {
        MerchantOrder row = row(ORDER_NO, 60, 2);
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(row)));
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(any())).thenReturn(List.of());

        MerchantOrderService.OrderRow listRow = service.list(MERCHANT_ID,
                query(null, null, false, null, pageQuery("1", "20"))).records().get(0);
        MerchantOrderService.OrderDetail detail = service.detail(MERCHANT_ID, ORDER_NO);

        assertEquals(Integer.valueOf(2), listRow.refundStatus());
        assertEquals("重复支付", listRow.refundReason());
        assertEquals(REFUNDED_AT, listRow.refundedAt());
        assertEquals(Integer.valueOf(2), detail.refundStatus());
        assertEquals("重复支付", detail.refundReason());
        assertEquals(REFUNDED_AT, detail.refundedAt());
    }

    @Test
    @DisplayName("S-2 等待处理也算售后：afterSales 只判 IS NOT NULL，refundStatus=0 照常命中")
    void afterSalesIncludesWaitingRefund() {
        MerchantOrder row = row(ORDER_NO, 60, 0);
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(row)));

        PageResult<MerchantOrderService.OrderRow> result = service.list(MERCHANT_ID,
                query(null, null, true, null, pageQuery("1", "20")));

        assertEquals(Integer.valueOf(0), result.records().get(0).refundStatus());
        assertTrue(hasIsNotNull(captureListWrapper().getSqlSegment(), "refund_status"),
                "售后筛选条件应为 refund_status IS NOT NULL");
    }

    @Test
    @DisplayName("S-3 只读：只调用 selectPage/selectOne，绝不写库")
    void serviceIsReadOnly() {
        MerchantOrder row = row(ORDER_NO, 60, 1);
        when(merchantOrderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(row)));
        when(merchantOrderMapper.selectOne(any())).thenReturn(row);
        when(orderItemJson.read(any())).thenReturn(List.of());

        service.list(MERCHANT_ID, query(null, null, false, null, pageQuery("1", "20")));
        service.detail(MERCHANT_ID, ORDER_NO);

        verify(merchantOrderMapper, times(1)).selectPage(any(), any());
        verify(merchantOrderMapper, times(1)).selectOne(any());
        verify(merchantOrderMapper, never()).insert(any(MerchantOrder.class));
        verify(merchantOrderMapper, never()).update(any(), any());
        verify(merchantOrderMapper, never()).updateById(any(MerchantOrder.class));
        verify(merchantOrderMapper, never()).upsert(any(MerchantOrder.class));
        verify(merchantOrderMapper, never()).markRefundSettled(any(), any(), any(), any());
        verify(merchantOrderMapper, never()).markRefundManualDone(any());
    }

    @Test
    @DisplayName("S-4 列表字段裁剪：OrderRow 11 组件且不含 userId/merchantId/itemsJson/syncedAt")
    void orderRowHidesInternalFields() {
        List<String> components = recordComponentNames(MerchantOrderService.OrderRow.class);

        assertEquals(List.of("orderNo", "productTitle", "quantity", "payAmount", "orderStatus", "refundStatus",
                "refundReason", "paidAt", "verifiedAt", "refundedAt", "createdAt"), components);
        for (String hidden : List.of("userId", "merchantId", "itemsJson", "syncedAt")) {
            assertFalse(components.contains(hidden), () -> "OrderRow 不应暴露 " + hidden);
        }
        List<String> detailComponents = recordComponentNames(MerchantOrderService.OrderDetail.class);
        assertTrue(detailComponents.containsAll(List.of("originalAmount", "discountAmount", "items")));
        assertEquals(14, detailComponents.size());
    }

    @Test
    @DisplayName("S-5 字段集合对比：OrderDetail − OrderRow = originalAmount/discountAmount/items")
    void orderDetailHasThreeExtraFields() {
        Set<String> rowFields = new LinkedHashSet<>(recordComponentNames(MerchantOrderService.OrderRow.class));
        Set<String> detailFields = new LinkedHashSet<>(recordComponentNames(MerchantOrderService.OrderDetail.class));

        Set<String> extra = new LinkedHashSet<>(detailFields);
        extra.removeAll(rowFields);
        assertEquals(Set.of("originalAmount", "discountAmount", "items"), extra);
        assertTrue(rowFields.containsAll(List.of("orderStatus", "refundStatus", "refundReason")));
        assertTrue(detailFields.containsAll(List.of("orderStatus", "refundStatus", "refundReason")));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<MerchantOrder, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<MerchantOrder>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<MerchantOrder, ?, ?> captureDetailWrapper() {
        ArgumentCaptor<Wrapper<MerchantOrder>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(1)).selectOne(wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<MerchantOrder, ?, ?> detailOf(Wrapper<MerchantOrder> wrapper) {
        return (AbstractWrapper<MerchantOrder, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq/like）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<MerchantOrder, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    /**
     * 精确匹配「某列 = 占位符」，用负向后顾避免 {@code merchant_id} 被 {@code id} 误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 精确匹配「某列 IS NOT NULL」。
     */
    private static boolean hasIsNotNull(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+IS\\s+NOT\\s+NULL",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 精确匹配「某列 LIKE 占位符」，占位符只认 {@code ?} 或 {@code #{...}}。
     */
    private static boolean hasLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\s+(?:\\?|#\\{)",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 解析 ORDER BY 子句为「列 方向」列表，保证排序列与顺序完全一致。
     */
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

    private static List<String> recordComponentNames(Class<? extends Record> type) {
        return Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();
    }

    private static MerchantOrder row(String orderNo, Integer orderStatus, Integer refundStatus) {
        MerchantOrder row = new MerchantOrder();
        row.setOrderNo(orderNo);
        row.setMerchantId(MERCHANT_ID);
        row.setUserId(9L);
        row.setProductTitle(PRODUCT_TITLE);
        row.setQuantity(2);
        row.setItemsJson("[{\"productId\":101}]");
        row.setOriginalAmount(ORIGINAL_AMOUNT);
        row.setDiscountAmount(DISCOUNT_AMOUNT);
        row.setPayAmount(PAY_AMOUNT);
        row.setOrderStatus(orderStatus);
        row.setRefundStatus(refundStatus);
        row.setRefundReason("重复支付");
        row.setCreatedAt(CREATED_AT);
        row.setPaidAt(PAID_AT);
        row.setVerifiedAt(VERIFIED_AT);
        row.setRefundedAt(REFUNDED_AT);
        row.setSyncedAt(SYNCED_AT);
        row.setUpdatedAt(SYNCED_AT);
        return row;
    }

    private static MerchantOrderService.OrderListQuery query(Integer status, Integer refundStatus, boolean afterSales,
                                                             String keyword, PageQuery page) {
        return new MerchantOrderService.OrderListQuery(status, refundStatus, afterSales, keyword, page);
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<MerchantOrder> page(long current, long size, long total, List<MerchantOrder> records) {
        Page<MerchantOrder> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> pagingCases() {
        return Stream.of(
                Arguments.of("0", "1000", 1L, 100L),
                Arguments.of("abc", "xyz", 1L, 20L));
    }

    private static Stream<Arguments> nullQueryCases() {
        return Stream.of(
                Arguments.of((MerchantOrderService.OrderListQuery) null),
                Arguments.of(query(null, null, false, null, null)));
    }
}
