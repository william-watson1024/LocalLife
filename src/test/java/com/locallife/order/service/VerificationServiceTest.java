package com.locallife.order.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderVerification;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.event.VerificationCompletedEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mapper.OrderVerificationMapper;
import com.locallife.order.mapper.OrderVoucherRouteMapper;
import com.locallife.order.readmodel.MerchantVerification;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 核销主流程的单元测试：券码归一化、订单归属/状态机、幂等重复核销、账本与读模型查询。
 * <p>
 * 核销会同时改订单状态、写唯一键账本并发布两类事件；任何一步顺序/文案/字段错都会造成重复核销或
 * 账本缺失。这里按 22 个规格测试点锁定异常码、Result/账本字段、Wrapper 条件与事件顺序。
 */
class VerificationServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final Long STAFF_ID = 9L;
    private static final Long USER_ID = 7L;
    private static final String ORDER_NO = "NO";
    private static final String VOUCHER_CODE = "88888888";
    private static final String TITLE = "商品";
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("100.00");
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 8, 9, 0);

    private OrderMapper orderMapper;
    private OrderVerificationMapper verificationMapper;
    private OrderVoucherRouteMapper voucherRouteMapper;
    private MerchantVerificationMapper merchantVerificationMapper;
    private MerchantNotificationPort merchantNotifications;
    private ApplicationEventPublisher events;
    private VerificationService service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, OrderVerification.class);
    }

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        verificationMapper = mock(OrderVerificationMapper.class);
        voucherRouteMapper = mock(OrderVoucherRouteMapper.class);
        merchantVerificationMapper = mock(MerchantVerificationMapper.class);
        merchantNotifications = mock(MerchantNotificationPort.class);
        events = mock(ApplicationEventPublisher.class);
        service = new VerificationService(orderMapper, verificationMapper, voucherRouteMapper,
                merchantVerificationMapper, merchantNotifications, events);
    }

    // ----------------------------------------------------------------- preview

    @Test
    @DisplayName("P-1 已支付预览：返回订单快照，alreadyVerified=false，不写库不发事件")
    void previewReturnsPaidOrder() {
        Order order = order(Order.PAID);
        stubProbe(VOUCHER_CODE, order);

        VerificationService.Result result = service.preview(MERCHANT_ID, VOUCHER_CODE);

        assertEquals(expectedResult(order, false), result);
        verify(orderMapper, never()).selectByOrderNoForUpdate(any(), any());
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @Test
    @DisplayName("P-2 已核销预览：status=60、alreadyVerified=true，不发事件")
    void previewReturnsAlreadyVerifiedOrder() {
        Order order = order(Order.VERIFIED);
        stubProbe(VOUCHER_CODE, order);

        VerificationService.Result result = service.preview(MERCHANT_ID, VOUCHER_CODE);

        assertEquals(expectedResult(order, true), result);
        assertTrue(result.alreadyVerified());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "1234567", "123456789", "abcd1234", "1234-5678"})
    @DisplayName("P-3 券码格式非法：PARAM_ERROR「券码为 8 位数字」，不查路由")
    void previewRejectsInvalidCode(String rawCode) {
        assertBizError(ResultCode.PARAM_ERROR, "券码为 8 位数字", () -> service.preview(MERCHANT_ID, rawCode));

        verifyNoInteractions(voucherRouteMapper, orderMapper, verificationMapper, merchantNotifications, events);
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("missingOrMismatchedCodes")
    void previewRejectsMissingVoucher(OrderVoucherRouteMapper.Route route, Order order) {
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route);
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);

        assertBizError(ResultCode.NOT_FOUND, "券码不存在", () -> service.preview(MERCHANT_ID, VOUCHER_CODE));

        verify(orderMapper, never()).selectByOrderNoForUpdate(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @ParameterizedTest(name = "merchantId={0}, orderMerchant={1}, status={2}")
    @MethodSource("foreignPreviewOrders")
    @DisplayName("P-5 非本店/merchantId 为 null：FORBIDDEN「该券不属于本店」，已核销也先报归属")
    void previewRejectsForeignOrder(Long inputMerchantId, Order order) {
        stubProbe(VOUCHER_CODE, order);

        assertBizError(ResultCode.FORBIDDEN, "该券不属于本店",
                () -> service.preview(inputMerchantId, VOUCHER_CODE));

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("unverifiableStatuses")
    @DisplayName("P-6 不可核销状态：对应 BIZ_ERROR 文案，不写库不发事件")
    void previewRejectsUnverifiableStatus(int status, String expectedMessage) {
        Order order = order(status);
        stubProbe(VOUCHER_CODE, order);

        assertBizError(ResultCode.BIZ_ERROR, expectedMessage, () -> service.preview(MERCHANT_ID, VOUCHER_CODE));

        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    // ------------------------------------------------------------------ verify

    @Test
    void queuesVerificationBeforePublishing() {
        stubVerifyHappy(VOUCHER_CODE, order(Order.PAID));
        service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE);
        var sequence = org.mockito.Mockito.inOrder(verificationMapper, events);
        sequence.verify(verificationMapper).insert(any(OrderVerification.class));
        sequence.verify(verificationMapper).enqueue(ORDER_NO);
        sequence.verify(events).publishEvent(any(VerificationCompletedEvent.class));
    }

    @Test
    void missingOutboxInsertAbortsVerification() {
        stubVerifyHappy(VOUCHER_CODE, order(Order.PAID));
        when(verificationMapper.enqueue(ORDER_NO)).thenReturn(0);
        assertThrows(BizException.class, () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("V-1 正常核销：条件更新、账本字段、两类事件与 verifiedAt 精确")
    void verifyCompletesVerification() {
        Order order = order(Order.PAID);
        stubVerifyHappy(VOUCHER_CODE, order);

        VerificationService.Result result = service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE);

        assertAllVerifyResult(result);
        LocalDateTime verifiedAt = result.verifiedAt();
        assertNotNull(verifiedAt);
        assertEquals(0, verifiedAt.getNano());

        ArgumentCaptor<Wrapper<Order>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<Order, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("user_id"));
        assertTrue(where.contains("id"));
        assertTrue(where.contains("status"));
        assertTrue(set.contains("status"));
        assertTrue(set.contains("verified_at"));
        assertTrue(params.containsValue(USER_ID));
        assertTrue(params.containsValue(order.getId()));
        assertTrue(params.containsValue(Order.PAID));
        assertTrue(params.containsValue(Order.VERIFIED));
        assertTrue(params.containsValue(verifiedAt));

        ArgumentCaptor<OrderVerification> recordCaptor = ArgumentCaptor.forClass(OrderVerification.class);
        verify(verificationMapper, times(1)).insert(recordCaptor.capture());
        OrderVerification record = recordCaptor.getValue();
        assertEquals(Long.valueOf(900L), record.getId());
        assertEquals(ORDER_NO, record.getOrderNo());
        assertEquals(MERCHANT_ID, record.getMerchantId());
        assertEquals(STAFF_ID, record.getStaffId());
        assertEquals(verifiedAt, record.getVerifiedAt());
        assertEquals(VOUCHER_CODE, record.getVoucherCode());
        assertEquals(TITLE, record.getProductTitle());
        assertEquals(Integer.valueOf(2), record.getQuantity());
        assertEquals(PAY_AMOUNT, record.getPayAmount());
        assertEquals(PAID_AT, record.getPaidAt());
        assertNull(record.getCreatedAt());

        List<Object> published = captureEvents(2);
        VerificationCompletedEvent completed = (VerificationCompletedEvent) published.get(0);
        MerchantOrderEvent merchantEvent = (MerchantOrderEvent) published.get(1);
        assertSame(record, completed.record());
        assertAll(
                () -> assertEquals(MerchantOrderEvent.Type.VERIFIED, merchantEvent.type()),
                () -> assertEquals(ORDER_NO, merchantEvent.orderNo()),
                () -> assertSame(order, merchantEvent.order()),
                () -> assertEquals(Integer.valueOf(Order.VERIFIED), merchantEvent.order().getStatus()),
                () -> assertNull(merchantEvent.refund()));
        verify(merchantNotifications, never()).notifyVerifyConflict(any(), any());
    }

    @Test
    @DisplayName("V-2 券码带空白：先删空白再查路由并核销")
    void verifyNormalizesWhitespaceInCode() {
        Order order = order(Order.PAID);
        order.setVoucherCode("12345678");
        stubVerifyHappy("12345678", order);

        VerificationService.Result result = service.verify(MERCHANT_ID, STAFF_ID, "12 34 56 78");

        assertEquals(Integer.valueOf(Order.VERIFIED), result.status());
        verify(voucherRouteMapper).find("12345678");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"1234567", "abcd1234", "1234-5678"})
    @DisplayName("V-3 非法券码：PARAM_ERROR「券码为 8 位数字」，零副作用")
    void verifyRejectsInvalidCode(String rawCode) {
        assertBizError(ResultCode.PARAM_ERROR, "券码为 8 位数字",
                () -> service.verify(MERCHANT_ID, STAFF_ID, rawCode));

        verifyNoInteractions(voucherRouteMapper, orderMapper, verificationMapper, merchantNotifications, events);
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("missingOrMismatchedCodes")
    @DisplayName("V-4 券码/订单不存在：NOT_FOUND「券码不存在」，不加锁")
    void verifyRejectsMissingVoucher(OrderVoucherRouteMapper.Route route, Order order) {
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route);
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);

        assertBizError(ResultCode.NOT_FOUND, "券码不存在",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(orderMapper, never()).selectByOrderNoForUpdate(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @Test
    @DisplayName("V-5 probe 不属于本店：FORBIDDEN「该券不属于本店」，不锁行")
    void verifyRejectsForeignProbe() {
        Order probe = order(Order.PAID);
        probe.setMerchantId(6L);
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(probe);

        assertBizError(ResultCode.FORBIDDEN, "该券不属于本店",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(orderMapper, never()).selectByOrderNoForUpdate(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @ParameterizedTest(name = "locked={0}")
    @MethodSource("missingOrMismatchedLockedOrders")
    @DisplayName("V-6 锁行时订单消失/券码变化：NOT_FOUND「券码不存在」，不写库")
    void verifyRejectsMissingLockedOrder(Order locked) {
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID));
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked);

        assertBizError(ResultCode.NOT_FOUND, "券码不存在",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @Test
    @DisplayName("V-7 锁行后归属变化：FORBIDDEN「该券不属于本店」，不写库")
    void verifyRejectsForeignLockedOrder() {
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID));
        Order locked = order(Order.PAID);
        locked.setMerchantId(6L);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked);

        assertBizError(ResultCode.FORBIDDEN, "该券不属于本店",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @Test
    @DisplayName("V-8 重复核销且有记录：alreadyVerified=true，补发两条事件，不更新不写记录")
    void verifyRepeatsWithExistingRecord() {
        Order probe = order(Order.PAID);
        Order locked = order(Order.VERIFIED);
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(probe);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(locked);
        OrderVerification existing = record(locked);
        when(verificationMapper.selectOne(any())).thenReturn(existing);

        VerificationService.Result result = service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE);

        assertTrue(result.alreadyVerified());
        assertEquals(Integer.valueOf(Order.VERIFIED), result.status());
        verify(orderMapper, never()).update(any(), any());
        verify(verificationMapper, never()).insert(any(OrderVerification.class));
        verify(merchantNotifications, never()).notifyVerifyConflict(any(), any());
        ArgumentCaptor<Wrapper<OrderVerification>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(verificationMapper, times(1)).selectOne(wrapperCaptor.capture());
        assertOrderNoLookup(wrapperCaptor.getValue());
        List<Object> published = captureEvents(2);
        assertSame(existing, ((VerificationCompletedEvent) published.get(0)).record());
        assertEquals(MerchantOrderEvent.Type.VERIFIED, ((MerchantOrderEvent) published.get(1)).type());
    }

    @Test
    @DisplayName("V-9 重复核销但记录缺失：alreadyVerified=true，0 个事件，不补记录不报错")
    void verifyRepeatsWithoutRecordSilently() {
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID));
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(Order.VERIFIED));
        when(verificationMapper.selectOne(any())).thenReturn(null);

        VerificationService.Result result = service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE);

        assertTrue(result.alreadyVerified());
        verify(orderMapper, never()).update(any(), any());
        verify(verificationMapper, never()).insert(any(OrderVerification.class));
        ArgumentCaptor<Wrapper<OrderVerification>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(verificationMapper, times(1)).selectOne(wrapperCaptor.capture());
        assertOrderNoLookup(wrapperCaptor.getValue());
        verifyNoInteractions(events);
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("lockedUnverifiableStatuses")
    @DisplayName("V-10 锁行后状态不可核销：对应 BIZ_ERROR 文案，不写库不发事件")
    void verifyRejectsUnverifiableLockedStatus(int status, String expectedMessage) {
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID));
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(status));

        assertBizError(ResultCode.BIZ_ERROR, expectedMessage,
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(verificationMapper, merchantNotifications, events);
    }

    @Test
    @DisplayName("V-11 条件更新 0 行：BIZ_ERROR「订单状态已变更，请重新查询后再核销」，不写记录")
    void verifyRejectsFailedConditionalUpdate() {
        Order order = order(Order.PAID);
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "订单状态已变更，请重新查询后再核销",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(verificationMapper, never()).insert(any(OrderVerification.class));
        verifyNoInteractions(events);
    }

    @ParameterizedTest(name = "notifyThrows={0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("V-12 核销记录唯一键冲突：通知本店并抛统一业务异常，通知异常被吞")
    void verifyHandlesDuplicateVerificationRecord(boolean notifyThrows) {
        Order order = order(Order.PAID);
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(verificationMapper.insert(any(OrderVerification.class)))
                .thenThrow(new DuplicateKeyException("uk_order"));
        if (notifyThrows) {
            doThrow(new RuntimeException("notify down")).when(merchantNotifications)
                    .notifyVerifyConflict(MERCHANT_ID, ORDER_NO);
        }

        assertBizError(ResultCode.BIZ_ERROR, "核销记录冲突，本次核销未生效，请重试",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(merchantNotifications, times(1)).notifyVerifyConflict(MERCHANT_ID, ORDER_NO);
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("V-13 核销记录 insert 返回 0：SYSTEM_ERROR「核销记录写入失败」，不发事件")
    void verifyRejectsZeroInsertResult() {
        Order order = order(Order.PAID);
        when(voucherRouteMapper.find(VOUCHER_CODE)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(verificationMapper.insert(any(OrderVerification.class))).thenReturn(0);

        assertBizError(ResultCode.SYSTEM_ERROR, "核销记录写入失败",
                () -> service.verify(MERCHANT_ID, STAFF_ID, VOUCHER_CODE));

        verify(verificationMapper, times(1)).insert(any(OrderVerification.class));
        verify(merchantNotifications, never()).notifyVerifyConflict(any(), any());
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("V-14 staffId 为 null：PARAM_ERROR「核销员工不能为空」，不查库")
    void verifyRejectsNullStaffId() {
        assertBizError(ResultCode.PARAM_ERROR, "核销员工不能为空",
                () -> service.verify(MERCHANT_ID, null, VOUCHER_CODE));

        verifyNoInteractions(orderMapper, voucherRouteMapper, verificationMapper,
                merchantNotifications, events);
    }

    // ------------------------------------------------------------------- today

    @Test
    @DisplayName("T-1 读模型开启：从 merchant_verification 取当天记录，status=60/already=true")
    void todayUsesReadModelWhenEnabled() {
        ReflectionTestUtils.setField(service, "readModelEnabled", true);
        MerchantVerification first = merchantRow("NO", "商品A");
        MerchantVerification second = merchantRow("NO2", "商品B");
        LocalDateTime since = LocalDate.now().atStartOfDay();
        when(merchantVerificationMapper.selectToday(MERCHANT_ID, since)).thenReturn(List.of(first, second));

        List<VerificationService.Result> results = service.today(MERCHANT_ID);

        assertEquals(2, results.size());
        assertEquals(merchantResult(first), results.get(0));
        assertEquals(merchantResult(second), results.get(1));
        verify(verificationMapper, never()).selectToday(any(), any());
    }

    @Test
    @DisplayName("T-2 读模型关闭：从 order_verification 取当天记录，status=60/already=true")
    void todayUsesLedgerWhenReadModelDisabled() {
        OrderVerification record = record(order(Order.VERIFIED));
        LocalDateTime since = LocalDate.now().atStartOfDay();
        when(verificationMapper.selectToday(MERCHANT_ID, since)).thenReturn(List.of(record));

        List<VerificationService.Result> results = service.today(MERCHANT_ID);

        assertEquals(List.of(ledgerResult(record)), results);
        verify(merchantVerificationMapper, never()).selectToday(any(), any());
    }

    @ParameterizedTest(name = "readModelEnabled={0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("T-3 空结果：对应数据源返回空列表")
    void todayReturnsEmptyList(boolean readModelEnabled) {
        ReflectionTestUtils.setField(service, "readModelEnabled", readModelEnabled);
        LocalDateTime since = LocalDate.now().atStartOfDay();
        if (readModelEnabled) {
            when(merchantVerificationMapper.selectToday(MERCHANT_ID, since)).thenReturn(List.of());
        } else {
            when(verificationMapper.selectToday(MERCHANT_ID, since)).thenReturn(List.of());
        }

        assertTrue(service.today(MERCHANT_ID).isEmpty());
    }

    @ParameterizedTest(name = "readModelEnabled={0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("T-4 查询异常：对应数据源异常原样抛出")
    void todayPropagatesMapperFailure(boolean readModelEnabled) {
        ReflectionTestUtils.setField(service, "readModelEnabled", readModelEnabled);
        RuntimeException failure = new RuntimeException("db down");
        LocalDateTime since = LocalDate.now().atStartOfDay();
        if (readModelEnabled) {
            when(merchantVerificationMapper.selectToday(MERCHANT_ID, since)).thenThrow(failure);
        } else {
            when(verificationMapper.selectToday(MERCHANT_ID, since)).thenThrow(failure);
        }

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.today(MERCHANT_ID));

        assertSame(failure, thrown);
    }

    // ---------------------------------------------------------------- helpers

    private void stubProbe(String normalizedCode, Order order) {
        when(voucherRouteMapper.find(normalizedCode)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);
    }

    private void stubVerifyHappy(String normalizedCode, Order order) {
        when(verificationMapper.enqueue(ORDER_NO)).thenReturn(1);
        when(voucherRouteMapper.find(normalizedCode)).thenReturn(route());
        when(orderMapper.selectByOrderNo(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        doAnswer(invocation -> {
            OrderVerification record = invocation.getArgument(0);
            record.setId(900L);
            return 1;
        }).when(verificationMapper).insert(any(OrderVerification.class));
    }

    private void assertAllVerifyResult(VerificationService.Result result) {
        assertEquals(ORDER_NO, result.orderNo());
        assertEquals(VOUCHER_CODE, result.voucherCode());
        assertEquals(Integer.valueOf(Order.VERIFIED), result.status());
        assertEquals(TITLE, result.productTitle());
        assertEquals(Integer.valueOf(2), result.quantity());
        assertEquals(PAY_AMOUNT, result.payAmount());
        assertEquals(PAID_AT, result.paidAt());
        assertFalse(result.alreadyVerified());
    }

    private List<Object> captureEvents(int count) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(count)).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<Order, ?, ?> detailOf(Wrapper<Order> wrapper) {
        return (AbstractWrapper<Order, ?, ?>) wrapper;
    }

    private static void assertOrderNoLookup(Wrapper<OrderVerification> wrapper) {
        AbstractWrapper<OrderVerification, ?, ?> detail =
                (AbstractWrapper<OrderVerification, ?, ?>) wrapper;
        String where = detail.getSqlSegment();
        Map<String, Object> params = detail.getParamNameValuePairs();
        assertTrue(Pattern.compile("(?<![\\w])order_no\\s*=", Pattern.CASE_INSENSITIVE)
                .matcher(where).find(), "必须按独立 order_no 查询核销记录");
        assertEquals(1, params.size());
        assertTrue(params.containsValue(ORDER_NO));
    }

    private static OrderVoucherRouteMapper.Route route() {
        return new OrderVoucherRouteMapper.Route(USER_ID, ORDER_NO);
    }

    private static Order order(int status) {
        Order order = new Order();
        order.setId(100L);
        order.setOrderNo(ORDER_NO);
        order.setUserId(USER_ID);
        order.setMerchantId(MERCHANT_ID);
        order.setProductTitle(TITLE);
        order.setQuantity(2);
        order.setPayAmount(PAY_AMOUNT);
        order.setPaidAt(PAID_AT);
        order.setVoucherCode(VOUCHER_CODE);
        order.setStatus(status);
        return order;
    }

    private static OrderVerification record(Order order) {
        OrderVerification record = new OrderVerification();
        record.setId(900L);
        record.setOrderNo(order.getOrderNo());
        record.setMerchantId(order.getMerchantId());
        record.setStaffId(STAFF_ID);
        record.setVerifiedAt(LocalDateTime.of(2026, 12, 8, 10, 0));
        record.setVoucherCode(order.getVoucherCode());
        record.setProductTitle(order.getProductTitle());
        record.setQuantity(order.getQuantity());
        record.setPayAmount(order.getPayAmount());
        record.setPaidAt(order.getPaidAt());
        return record;
    }

    private static MerchantVerification merchantRow(String orderNo, String title) {
        MerchantVerification row = new MerchantVerification();
        row.setOrderNo(orderNo);
        row.setMerchantId(MERCHANT_ID);
        row.setStaffId(STAFF_ID);
        row.setVerifiedAt(LocalDateTime.of(2026, 12, 8, 10, 0));
        row.setVoucherCode(VOUCHER_CODE);
        row.setProductTitle(title);
        row.setQuantity(2);
        row.setPayAmount(PAY_AMOUNT);
        row.setPaidAt(PAID_AT);
        row.setSyncedAt(LocalDateTime.of(2026, 12, 8, 10, 1));
        return row;
    }

    private static VerificationService.Result expectedResult(Order order, boolean alreadyVerified) {
        return new VerificationService.Result(order.getOrderNo(), order.getVoucherCode(), order.getStatus(),
                order.getProductTitle(), order.getQuantity(), order.getPayAmount(), order.getPaidAt(),
                order.getVerifiedAt(), alreadyVerified);
    }

    private static VerificationService.Result ledgerResult(OrderVerification record) {
        return new VerificationService.Result(record.getOrderNo(), record.getVoucherCode(),
                Integer.valueOf(Order.VERIFIED), record.getProductTitle(), record.getQuantity(),
                record.getPayAmount(), record.getPaidAt(), record.getVerifiedAt(), true);
    }

    private static VerificationService.Result merchantResult(MerchantVerification row) {
        return new VerificationService.Result(row.getOrderNo(), row.getVoucherCode(),
                Integer.valueOf(Order.VERIFIED), row.getProductTitle(), row.getQuantity(),
                row.getPayAmount(), row.getPaidAt(), row.getVerifiedAt(), true);
    }

    private static Stream<Arguments> missingOrMismatchedCodes() {
        Order mismatched = order(Order.PAID);
        mismatched.setVoucherCode("99999999");
        return Stream.of(
                Arguments.of(null, order(Order.PAID)),
                Arguments.of(route(), null),
                Arguments.of(route(), mismatched));
    }

    private static Stream<Arguments> foreignPreviewOrders() {
        Order foreign = order(Order.PAID);
        foreign.setMerchantId(6L);
        Order verifiedOwn = order(Order.VERIFIED);
        return Stream.of(
                Arguments.of(MERCHANT_ID, foreign),
                Arguments.of((Long) null, verifiedOwn));
    }

    private static Stream<Arguments> unverifiableStatuses() {
        return Stream.of(
                Arguments.of(Order.WAIT_PAY, "订单未支付，无法核销"),
                Arguments.of(Order.CANCELLED, "订单已取消"),
                Arguments.of(Order.TIMEOUT_CLOSED, "订单已超时关闭"),
                Arguments.of(Order.ABNORMAL, "订单状态异常，请联系客服"),
                Arguments.of(Order.REFUNDING, "订单退款中，不能核销"),
                Arguments.of(Order.REFUNDED, "订单已退款，不能核销"),
                Arguments.of(0, "订单状态不支持核销"),
                Arguments.of(99, "订单状态不支持核销"));
    }

    private static Stream<Arguments> lockedUnverifiableStatuses() {
        return Stream.of(
                Arguments.of(Order.REFUNDED, "订单已退款，不能核销"),
                Arguments.of(Order.WAIT_PAY, "订单未支付，无法核销"),
                Arguments.of(Order.CANCELLED, "订单已取消"),
                Arguments.of(Order.REFUNDING, "订单退款中，不能核销"),
                Arguments.of(99, "订单状态不支持核销"));
    }

    private static Stream<Arguments> missingOrMismatchedLockedOrders() {
        Order mismatched = order(Order.PAID);
        mismatched.setVoucherCode("99999999");
        return Stream.of(
                Arguments.of((Order) null),
                Arguments.of(mismatched));
    }
}
