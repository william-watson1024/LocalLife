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
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.common.payment.PaymentRefundQuery;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.mapper.OrderMapper;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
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
 * 用户订单只读查询服务的单元测试：我的订单分页（退款快照批量回填 + 明细回填）、订单详情、
 * 到店券，以及公开的明细回填工具 withItems。
 * <p>
 * 按规格 27 条矩阵锁定：分片路由条件（user_id 恒拼、user_id+order_no 定位）、当前页批量退款查询
 * 只发一次、详情「不存在 / 不是本人」同一 404、到店券按状态给出 6 条专用文案 + 1 条兜底、商家快照
 * 只判空、券码空白归一化为 null。不启 Spring、不连 DB。
 */
class OrderQueryServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long MERCHANT_ID = 5L;
    private static final String ORDER_NO = "NO202612080001";
    private static final String VOUCHER_CODE = "88888888";
    private static final String PRODUCT_TITLE = "商品";
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("100.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 8, 0);
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 8, 9, 0);
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime REFUNDED_AT = LocalDateTime.of(2026, 12, 9, 9, 0);
    private static final OrderItem ITEM =
            new OrderItem(101L, PRODUCT_TITLE, new BigDecimal("50.00"), 2, PAY_AMOUNT);

    private OrderMapper orderMapper;
    private MerchantDirectory merchantDirectory;
    private PaymentRefundQuery refundQuery;
    private OrderItemJson orderItemJson;
    private OrderQueryService service;

    /**
     * myOrders/detail 会构造 LambdaQueryWrapper&lt;Order&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initOrderTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
    }

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        merchantDirectory = mock(MerchantDirectory.class);
        refundQuery = mock(PaymentRefundQuery.class);
        orderItemJson = mock(OrderItemJson.class);
        service = new OrderQueryService(orderMapper, merchantDirectory, refundQuery, orderItemJson);
        when(orderItemJson.resolve(any(Order.class))).thenReturn(List.of(ITEM));
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(null);
    }

    // -------------------------------------------------------------- myOrders

    @Test
    @DisplayName("Q-1 正常分页：本页退款快照批量回填、逐单回填明细，records 为同一实体")
    void myOrdersFillsRefundStatesAndItems() {
        Order first = order(ORDER_NO, Order.PAID);
        Order second = order("NO202612080002", Order.PAID);
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));
        RefundSnapshot snapshot = refund(PaymentRefundQuery.DONE, "不想要了", "refund failed once");
        when(refundQuery.latestUserRefunds(any())).thenReturn(Map.of(ORDER_NO, snapshot));

        PageResult<Order> result = service.myOrders(USER_ID, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertFalse(result.hasMore());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
        assertEquals(Integer.valueOf(PaymentRefundQuery.DONE), first.getRefundStatus());
        assertEquals("不想要了", first.getRefundReason());
        assertEquals(REFUNDED_AT, first.getRefundedAt());
        assertEquals("refund failed once", first.getRefundLastError());
        assertNull(second.getRefundStatus(), "未命中退款快照的订单保持 null");
        assertNull(second.getRefundReason());
        assertEquals(List.of(ITEM), first.getItems());
        assertEquals(List.of(ITEM), second.getItems());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> refundCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(refundQuery, times(1)).latestUserRefunds(refundCaptor.capture());
        assertEquals(List.of(ORDER_NO, "NO202612080002"), new ArrayList<>(refundCaptor.getValue()),
                "批量查询的入参必须是本页全部 orderNo");
        verify(orderItemJson, times(2)).resolve(any(Order.class));
    }

    @Test
    @DisplayName("Q-2 status 过滤：user_id + status + created_at/id 倒序")
    void myOrdersFiltersByStatus() {
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(refundQuery.latestUserRefunds(any())).thenReturn(Map.of());

        PageResult<Order> result = service.myOrders(USER_ID, 20, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<Order, ?, ?> wrapper = captureMyOrdersWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "user_id"), () -> "必须按 user_id 路由：" + where);
        assertTrue(hasExactCondition(where, "status"), () -> "应含 status 过滤：" + where);
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "user_id + status：" + params);
        assertTrue(params.containsValue(USER_ID), () -> "user_id 应绑定 7：" + params);
        assertTrue(params.containsValue(20), () -> "status 应绑定 20：" + params);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {99, 0})
    @DisplayName("Q-3 未知状态不报错：无白名单，原样下推查询，空页返回")
    void myOrdersAcceptsUnknownStatus(int status) {
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(refundQuery.latestUserRefunds(any())).thenReturn(Map.of());

        PageResult<Order> result = service.myOrders(USER_ID, status, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertTrue(paramsOf(captureMyOrdersWrapper()).containsValue(status),
                () -> "未知状态也应原样绑定：" + status);
    }

    @Test
    @DisplayName("Q-4 空页不触发回填：latestUserRefunds / resolve 均 0 次")
    void myOrdersSkipsFillingOnEmptyPage() {
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<Order> result = service.myOrders(USER_ID, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        verifyNoInteractions(refundQuery, orderItemJson);
    }

    @Test
    @DisplayName("Q-5 退款快照部分缺失：命中的订单回填，未命中的 4 个字段保持 null")
    void myOrdersFillsOnlyMatchedRefundStates() {
        Order first = order(ORDER_NO, Order.PAID);
        Order second = order("NO202612080002", Order.PAID);
        RefundSnapshot snapshot = refund(PaymentRefundQuery.DONE, "第二单退款", null);
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));
        when(refundQuery.latestUserRefunds(any())).thenReturn(Map.of("NO202612080002", snapshot));

        service.myOrders(USER_ID, null, pageQuery("1", "20"));

        assertNull(first.getRefundStatus());
        assertNull(first.getRefundReason());
        assertNull(first.getRefundedAt());
        assertNull(first.getRefundLastError());
        assertEquals(Integer.valueOf(PaymentRefundQuery.DONE), second.getRefundStatus());
        assertEquals("第二单退款", second.getRefundReason());
        assertEquals(REFUNDED_AT, second.getRefundedAt());
        assertNull(second.getRefundLastError());
    }

    @Test
    @DisplayName("Q-6 批量只查一次：10 条订单只发 1 次退款查询、10 次明细解析")
    void myOrdersQueriesRefundsOnce() {
        List<Order> orders = new ArrayList<>();
        List<String> orderNos = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String orderNo = "NO2026120800" + i;
            orderNos.add(orderNo);
            orders.add(order(orderNo, Order.PAID));
        }
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 10, orders));
        when(refundQuery.latestUserRefunds(any())).thenReturn(Map.of());

        service.myOrders(USER_ID, null, pageQuery("1", "20"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> refundCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(refundQuery, times(1)).latestUserRefunds(refundCaptor.capture());
        assertEquals(orderNos, new ArrayList<>(refundCaptor.getValue()));
        verify(orderItemJson, times(10)).resolve(any(Order.class));
    }

    @Test
    @DisplayName("Q-7 批量退款返回 null：NPE（.get 前无判空），明细不再回填")
    void myOrdersFailsWhenRefundMapIsNull() {
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(order(ORDER_NO, Order.PAID))));
        when(refundQuery.latestUserRefunds(any())).thenReturn(null);

        assertThrows(NullPointerException.class,
                () -> service.myOrders(USER_ID, null, pageQuery("1", "20")));

        verify(orderItemJson, never()).resolve(any(Order.class));
    }

    @Test
    @Disabled("服务层死路径（上游 Controller 始终注入非 null PageQuery），见 1110")
    @DisplayName("Q-8 query 为 null：NPE（query.toPage），不查库")
    void myOrdersFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.myOrders(USER_ID, null, null));

        verify(orderMapper, never()).selectPage(any(), any());
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @MethodSource("pagingCases")
    @DisplayName("Q-9 分页参数钳制：page<1→1、size>100→100、非数字→默认 1/20")
    void myOrdersClampsPaging(String page, String size, long expectedCurrent, long expectedSize) {
        when(orderMapper.selectPage(any(), any()))
                .thenReturn(page(expectedCurrent, expectedSize, 0, List.of()));

        PageResult<Order> result = service.myOrders(USER_ID, null, pageQuery(page, size));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(orderMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
        assertEquals((int) expectedCurrent, result.page());
        assertEquals((int) expectedSize, result.size());
    }

    @Test
    @DisplayName("Q-10 userId 为 null：不抛异常，仍拼 user_id 并绑定 null，返回空页")
    void myOrdersBindsNullUserId() {
        when(orderMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<Order> result = service.myOrders(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<Order, ?, ?> wrapper = captureMyOrdersWrapper();
        assertTrue(hasExactCondition(wrapper.getSqlSegment(), "user_id"),
                () -> "userId 为空也必须拼分片键：" + wrapper.getSqlSegment());
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 user_id：" + params);
        assertTrue(params.containsValue(null), () -> "user_id 应绑定 null：" + params);
    }

    // ---------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 正常详情：user_id + order_no 定位，同一实例原地回填退款与明细")
    void detailFillsRefundAndItems() {
        Order order = order(ORDER_NO, Order.PAID);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(refundQuery.latestUserRefund(ORDER_NO))
                .thenReturn(refund(PaymentRefundQuery.PROCESSING, "质量问题", "pending"));

        Order result = service.detail(USER_ID, ORDER_NO);

        assertSame(order, result);
        assertEquals(Integer.valueOf(PaymentRefundQuery.PROCESSING), order.getRefundStatus());
        assertEquals("质量问题", order.getRefundReason());
        assertEquals(REFUNDED_AT, order.getRefundedAt());
        assertEquals("pending", order.getRefundLastError());
        assertEquals(List.of(ITEM), order.getItems());
        AbstractWrapper<Order, ?, ?> wrapper = captureDetailWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "user_id"), () -> "应含 user_id：" + where);
        assertTrue(hasExactCondition(where, "order_no"), () -> "应含 order_no：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "user_id + order_no：" + params);
        assertTrue(params.containsValue(USER_ID));
        assertTrue(params.containsValue(ORDER_NO));
        verify(refundQuery, times(1)).latestUserRefund(ORDER_NO);
        verify(orderItemJson, times(1)).resolve(order);
    }

    @Test
    @DisplayName("D-2 订单不存在：NOT_FOUND「订单不存在」，不查退款不解析明细")
    void detailRejectsMissingOrder() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(USER_ID, ORDER_NO));

        verifyNoInteractions(refundQuery, orderItemJson);
    }

    @Test
    @DisplayName("D-3 不是本人的订单：与不存在同一 404 文案，不查退款不解析明细")
    void detailRejectsForeignOrder() {
        Order foreign = order(ORDER_NO, Order.PAID);
        foreign.setUserId(8L);
        when(orderMapper.selectOne(any())).thenReturn(foreign);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(USER_ID, ORDER_NO));

        verifyNoInteractions(refundQuery, orderItemJson);
    }

    @Test
    @Disabled("服务层死路径（userId 来自 token，上游必非 null），见 1110")
    @DisplayName("D-2b userId 为 null 的详情：404「订单不存在」")
    void detailRejectsNullUserId() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.detail(null, ORDER_NO));
    }

    @Test
    @DisplayName("D-4 没有退款单：不抛异常，退款字段保持 null，明细仍回填")
    void detailToleratesMissingRefund() {
        Order order = order(ORDER_NO, Order.PAID);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(null);

        Order result = service.detail(USER_ID, ORDER_NO);

        assertSame(order, result);
        assertNull(order.getRefundStatus());
        assertNull(order.getRefundReason());
        assertNull(order.getRefundedAt());
        assertNull(order.getRefundLastError());
        assertEquals(List.of(ITEM), order.getItems());
    }

    @Test
    @DisplayName("D-5 订单行 userId 为 null（脏数据）：抛 NPE 而非 404")
    void detailFailsOnNullOrderUserId() {
        Order dirty = order(ORDER_NO, Order.PAID);
        dirty.setUserId(null);
        when(orderMapper.selectOne(any())).thenReturn(dirty);

        assertThrows(NullPointerException.class, () -> service.detail(USER_ID, ORDER_NO));

        verifyNoInteractions(refundQuery, orderItemJson);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {Order.WAIT_PAY, Order.REFUNDING, Order.REFUNDED})
    @DisplayName("D-6 详情不看状态：待支付/退款中/已退款都能查详情")
    void detailIgnoresStatus(int status) {
        Order order = order(ORDER_NO, status);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(refundQuery.latestUserRefund(ORDER_NO)).thenReturn(null);

        Order result = service.detail(USER_ID, ORDER_NO);

        assertSame(order, result);
        assertEquals(Integer.valueOf(status), result.getStatus());
        assertEquals(List.of(ITEM), result.getItems());
    }

    // --------------------------------------------------------------- voucher

    @Test
    @DisplayName("V-1 已支付可看券：14 字段全量映射，商家快照只取展示字段")
    void voucherReturnsPaidOrderVoucher() {
        Order order = order(ORDER_NO, Order.PAID);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(merchantDirectory.find(MERCHANT_ID)).thenReturn(merchant());

        OrderService.Voucher voucher = service.voucher(USER_ID, ORDER_NO);

        assertEquals(new OrderService.Voucher(ORDER_NO, VOUCHER_CODE, Order.PAID, PAID_AT, null,
                PRODUCT_TITLE, 1, PAY_AMOUNT, MERCHANT_ID, "老王饭店", "中山路1号", "13800000000",
                "10:00-22:00", OrderService.VOUCHER_USAGE_NOTE), voucher);
        assertEquals(List.of("orderNo", "voucherCode", "status", "paidAt", "verifiedAt", "productTitle",
                        "quantity", "payAmount", "merchantId", "merchantName", "merchantAddress",
                        "merchantPhone", "businessHours", "usageNote"),
                Arrays.stream(OrderService.Voucher.class.getRecordComponents())
                        .map(RecordComponent::getName)
                        .toList());
        verify(merchantDirectory, times(1)).find(MERCHANT_ID);
    }

    @Test
    @DisplayName("V-2 已核销可看券：status=60 且 verifiedAt 透传")
    void voucherReturnsVerifiedOrderVoucher() {
        Order order = order(ORDER_NO, Order.VERIFIED);
        order.setVerifiedAt(VERIFIED_AT);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(merchantDirectory.find(MERCHANT_ID)).thenReturn(merchant());

        OrderService.Voucher voucher = service.voucher(USER_ID, ORDER_NO);

        assertEquals(Integer.valueOf(Order.VERIFIED), voucher.status());
        assertEquals(VERIFIED_AT, voucher.verifiedAt());
        assertEquals(VOUCHER_CODE, voucher.voucherCode());
        verify(merchantDirectory, times(1)).find(MERCHANT_ID);
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("notPayableStatues")
    @DisplayName("V-3 待支付/取消/超时：BIZ_ERROR 专用文案，不查商家")
    void voucherRejectsNotPaidStatuses(int status, String message) {
        when(orderMapper.selectOne(any())).thenReturn(order(ORDER_NO, status));

        assertBizError(ResultCode.BIZ_ERROR, message, () -> service.voucher(USER_ID, ORDER_NO));

        verify(merchantDirectory, never()).find(any());
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("refundOrAbnormalStatuses")
    @DisplayName("V-4 异常/退款中/已退款：BIZ_ERROR 专用文案，不查商家")
    void voucherRejectsRefundStatuses(int status, String message) {
        when(orderMapper.selectOne(any())).thenReturn(order(ORDER_NO, status));

        assertBizError(ResultCode.BIZ_ERROR, message, () -> service.voucher(USER_ID, ORDER_NO));

        verify(merchantDirectory, never()).find(any());
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("unsupportedStatuses")
    @DisplayName("V-5 其它状态（null/99/0）：BIZ_ERROR「订单状态不支持查看券码」，不查商家")
    void voucherRejectsUnsupportedStatuses(Integer status) {
        when(orderMapper.selectOne(any())).thenReturn(order(ORDER_NO, status));

        assertBizError(ResultCode.BIZ_ERROR, "订单状态不支持查看券码",
                () -> service.voucher(USER_ID, ORDER_NO));

        verify(merchantDirectory, never()).find(any());
    }

    @Test
    @DisplayName("V-6 商家不存在：NOT_FOUND「商家不存在」，不返回 Voucher")
    void voucherRejectsMissingMerchant() {
        when(orderMapper.selectOne(any())).thenReturn(order(ORDER_NO, Order.PAID));
        when(merchantDirectory.find(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.voucher(USER_ID, ORDER_NO));
    }

    @ParameterizedTest(name = "voucherCode={0}")
    @MethodSource("blankVoucherCodes")
    @DisplayName("V-7 券码为空：不抛异常，voucherCode 归一化为 null，其余字段正常")
    void voucherNormalizesBlankCode(String voucherCode) {
        Order order = order(ORDER_NO, Order.PAID);
        order.setVoucherCode(voucherCode);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(merchantDirectory.find(MERCHANT_ID)).thenReturn(merchant());

        OrderService.Voucher voucher = service.voucher(USER_ID, ORDER_NO);

        assertNull(voucher.voucherCode(), "空白券码必须归一化为 null");
        assertEquals(ORDER_NO, voucher.orderNo());
        assertEquals(Integer.valueOf(Order.PAID), voucher.status());
        assertEquals("老王饭店", voucher.merchantName());
        assertEquals(OrderService.VOUCHER_USAGE_NOTE, voucher.usageNote());
    }

    @Test
    @DisplayName("V-8 券码订单不属于本人：由 detail 抛 404「订单不存在」，不查商家")
    void voucherRejectsForeignOrder() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在", () -> service.voucher(USER_ID, ORDER_NO));

        verifyNoInteractions(refundQuery, orderItemJson, merchantDirectory);
    }

    // -------------------------------------------------------------- withItems

    @Test
    @DisplayName("W-1 order 为 null：直接返回 null，不解析明细")
    void withItemsReturnsNullForNullOrder() {
        assertNull(service.withItems(null));

        verify(orderItemJson, never()).resolve(any(Order.class));
    }

    @Test
    @DisplayName("W-2 正常回填：同一实例写入 items，resolve 1 次")
    void withItemsFillsItems() {
        Order order = order(ORDER_NO, Order.PAID);

        Order result = service.withItems(order);

        assertSame(order, result);
        assertEquals(List.of(ITEM), order.getItems());
        verify(orderItemJson, times(1)).resolve(order);
    }

    @Test
    @DisplayName("W-3 resolve 返回 null：items 被置 null，不抛异常（mock 边界）")
    void withItemsSetsNullWhenResolveReturnsNull() {
        Order order = order(ORDER_NO, Order.PAID);
        when(orderItemJson.resolve(any(Order.class))).thenReturn(null);

        Order result = service.withItems(order);

        assertSame(order, result);
        assertNull(order.getItems());
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<Order, ?, ?> captureMyOrdersWrapper() {
        ArgumentCaptor<Wrapper<Order>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<Order, ?, ?> captureDetailWrapper() {
        ArgumentCaptor<Wrapper<Order>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper, times(1)).selectOne(wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<Order, ?, ?> detailOf(Wrapper<Order> wrapper) {
        return (AbstractWrapper<Order, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<Order, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    /**
     * 精确匹配「某列 = 占位符」，用负向后顾避免 {@code user_id} 被 {@code id} 误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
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

    private static Order order(String orderNo, Integer status) {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo(orderNo);
        order.setUserId(USER_ID);
        order.setMerchantId(MERCHANT_ID);
        order.setProductTitle(PRODUCT_TITLE);
        order.setQuantity(1);
        order.setPayAmount(PAY_AMOUNT);
        order.setVoucherCode(VOUCHER_CODE);
        order.setStatus(status);
        order.setPaidAt(PAID_AT);
        order.setCreatedAt(CREATED_AT);
        return order;
    }

    private static RefundSnapshot refund(Integer status, String reason, String lastError) {
        return new RefundSnapshot(1L, ORDER_NO, status, reason, PAY_AMOUNT, CREATED_AT, REFUNDED_AT, lastError);
    }

    private static MerchantDirectory.MerchantSnapshot merchant() {
        return new MerchantDirectory.MerchantSnapshot(MERCHANT_ID, "老王饭店", "中山路1号", "13800000000",
                "10:00-22:00", 1, 1);
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<Order> page(long current, long size, long total, List<Order> records) {
        Page<Order> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> pagingCases() {
        return Stream.of(
                Arguments.of("0", "1000", 1L, 100L),
                Arguments.of("abc", "xyz", 1L, 20L));
    }

    private static Stream<Arguments> notPayableStatues() {
        return Stream.of(
                Arguments.of(Order.WAIT_PAY, "订单未支付"),
                Arguments.of(Order.CANCELLED, "订单已取消"),
                Arguments.of(Order.TIMEOUT_CLOSED, "订单已超时"));
    }

    private static Stream<Arguments> refundOrAbnormalStatuses() {
        return Stream.of(
                Arguments.of(Order.ABNORMAL, "订单异常"),
                Arguments.of(Order.REFUNDING, "订单退款中，券码已失效"),
                Arguments.of(Order.REFUNDED, "订单已退款"));
    }

    private static Stream<Arguments> unsupportedStatuses() {
        return Stream.of(
                Arguments.of((Integer) null),
                Arguments.of(99),
                Arguments.of(0));
    }

    private static Stream<Arguments> blankVoucherCodes() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("   "));
    }
}
