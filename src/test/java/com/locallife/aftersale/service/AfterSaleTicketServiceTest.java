package com.locallife.aftersale.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.aftersale.support.TicketNoGenerator;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.RecordComponent;
import java.time.LocalDateTime;
import java.util.Arrays;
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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 用户侧售后工单服务的单元测试：提交（初始待处理）、本人分页、本人详情。
 * <p>
 * 按规格 24 条矩阵锁定：参数校验顺序与文案原文、订单归属只走带锁查询且不读订单状态、同订单 0/1 工单
 * 挡板、工单号撞号重试 3 轮的边界（只吞 DuplicateKeyException）、列表只按 user_id 过滤并按
 * created_at+id 倒序、以及 create 的事务注解边界。不启 Spring、不连 DB。
 */
class AfterSaleTicketServiceTest {

    private static final Long USER_ID = 9L;
    private static final String ORDER_NO = "LL202612081200001234";
    private static final String TICKET_NO = "T202612081200000001";
    private static final long MERCHANT_ID = 5L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 12, 0);
    private static final LocalDateTime UPDATED_AT = LocalDateTime.of(2026, 12, 8, 13, 0);

    private AfterSaleTicketMapper ticketMapper;
    private OrderMapper orderMapper;
    private TicketNoGenerator ticketNoGenerator;
    private AfterSaleTicketService service;

    /**
     * list 会构造 LambdaQueryWrapper&lt;AfterSaleTicket&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initAfterSaleTicketTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                AfterSaleTicket.class);
    }

    @BeforeEach
    void setUp() {
        ticketMapper = mock(AfterSaleTicketMapper.class);
        orderMapper = mock(OrderMapper.class);
        ticketNoGenerator = mock(TicketNoGenerator.class);
        service = new AfterSaleTicketService(ticketMapper, orderMapper, ticketNoGenerator);
        when(ticketNoGenerator.next()).thenReturn(TICKET_NO);
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(Order.PAID));
        when(ticketMapper.countActiveByOrderNo(ORDER_NO)).thenReturn(0L);
        when(ticketMapper.insert(any(AfterSaleTicket.class))).thenReturn(1);
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("C-1 正常提交：文本 trim 后落库、orderId 快照商家、status=0、返回 8 字段视图")
    void createPersistsTrimmedTicket() {
        doAnswer(invocation -> {
            AfterSaleTicket ticket = invocation.getArgument(0);
            ticket.setCreatedAt(CREATED_AT);
            ticket.setUpdatedAt(UPDATED_AT);
            return 1;
        }).when(ticketMapper).insert(any(AfterSaleTicket.class));

        AfterSaleTicketService.TicketView view = service.create(USER_ID, " " + ORDER_NO + " ",
                " REFUND ", " 质量问题 ");

        ArgumentCaptor<AfterSaleTicket> insertCaptor = ArgumentCaptor.forClass(AfterSaleTicket.class);
        verify(ticketMapper, times(1)).insert(insertCaptor.capture());
        AfterSaleTicket inserted = insertCaptor.getValue();
        assertEquals(USER_ID, inserted.getUserId());
        assertEquals(ORDER_NO, inserted.getOrderNo());
        assertEquals(MERCHANT_ID, inserted.getMerchantId());
        assertEquals("REFUND", inserted.getType());
        assertEquals("质量问题", inserted.getReason());
        assertEquals(Integer.valueOf(AfterSaleTicket.STATUS_PENDING), inserted.getStatus());
        assertEquals(Integer.valueOf(0), inserted.getStatus());
        assertNull(inserted.getAdminId());
        assertNull(inserted.getAdminReply());
        assertEquals(TICKET_NO, inserted.getTicketNo());

        assertEquals(new AfterSaleTicketService.TicketView(TICKET_NO, ORDER_NO, "REFUND", "质量问题", 0,
                null, CREATED_AT, UPDATED_AT), view);
        verify(orderMapper, times(1)).selectByOrderNoForUpdate(USER_ID, ORDER_NO);
        verify(ticketMapper, times(1)).countActiveByOrderNo(ORDER_NO);
        verifyNoMoreInteractions(orderMapper);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("C-2 订单号空白：PARAM_ERROR「缺少订单号」，不查库")
    void createRejectsBlankOrderNo(String orderNo) {
        assertBizError(ResultCode.PARAM_ERROR, "缺少订单号",
                () -> service.create(USER_ID, orderNo, "REFUND", "质量问题"));

        verifyNoInteractions(orderMapper, ticketMapper);
    }

    @ParameterizedTest(name = "length={0}")
    @MethodSource("orderNoLengthCases")
    @DisplayName("C-3 订单号长度：32 位放行并原样落库，33 位 PARAM_ERROR「订单号不正确」")
    void createValidatesOrderNoLength(String orderNo, String expectedError) {
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError,
                    () -> service.create(USER_ID, orderNo, "REFUND", "质量问题"));

            verifyNoInteractions(orderMapper, ticketMapper);
            return;
        }

        when(orderMapper.selectByOrderNoForUpdate(USER_ID, orderNo)).thenReturn(order(Order.PAID));
        when(ticketMapper.countActiveByOrderNo(orderNo)).thenReturn(0L);

        service.create(USER_ID, orderNo, "REFUND", "质量问题");

        ArgumentCaptor<AfterSaleTicket> insertCaptor = ArgumentCaptor.forClass(AfterSaleTicket.class);
        verify(ticketMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(orderNo, insertCaptor.getValue().getOrderNo());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("C-4 类型空白：PARAM_ERROR「请选择售后类型」，不查库")
    void createRejectsBlankType(String type) {
        assertBizError(ResultCode.PARAM_ERROR, "请选择售后类型",
                () -> service.create(USER_ID, ORDER_NO, type, "质量问题"));

        verifyNoInteractions(orderMapper, ticketMapper);
    }

    @ParameterizedTest(name = "type={0}")
    @ValueSource(strings = {"refund", "Refund", "CANCEL", "REFUND2"})
    @DisplayName("C-5 类型非法（大小写敏感、必须精确）：PARAM_ERROR「售后类型不正确」")
    void createRejectsInvalidType(String type) {
        assertBizError(ResultCode.PARAM_ERROR, "售后类型不正确",
                () -> service.create(USER_ID, ORDER_NO, type, "质量问题"));

        verifyNoInteractions(orderMapper, ticketMapper);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("C-6 原因空白：PARAM_ERROR「请填写售后原因」，不查库")
    void createRejectsBlankReason(String reason) {
        assertBizError(ResultCode.PARAM_ERROR, "请填写售后原因",
                () -> service.create(USER_ID, ORDER_NO, "REFUND", reason));

        verifyNoInteractions(orderMapper, ticketMapper);
    }

    @ParameterizedTest(name = "length={0}")
    @MethodSource("reasonLengthCases")
    @DisplayName("C-7 原因长度：trim 后 500 放行、501 报 PARAM_ERROR「售后原因最多 500 字」")
    void createValidatesReasonLength(String reason, String expectedError) {
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError,
                    () -> service.create(USER_ID, ORDER_NO, "REFUND", reason));

            verifyNoInteractions(orderMapper, ticketMapper);
            return;
        }

        service.create(USER_ID, ORDER_NO, "REFUND", reason);

        ArgumentCaptor<AfterSaleTicket> insertCaptor = ArgumentCaptor.forClass(AfterSaleTicket.class);
        verify(ticketMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(500, insertCaptor.getValue().getReason().length());
        assertEquals("r".repeat(500), insertCaptor.getValue().getReason());
    }

    @Test
    @DisplayName("C-8 订单不存在/不属于该用户：NOT_FOUND「订单不存在」，不查 active 不 insert")
    void createRejectsMissingOrder() {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "订单不存在",
                () -> service.create(USER_ID, ORDER_NO, "REFUND", "质量问题"));

        verify(ticketMapper, never()).countActiveByOrderNo(any());
        verify(ticketMapper, never()).insert(any(AfterSaleTicket.class));
    }

    @ParameterizedTest(name = "activeCount={0}")
    @ValueSource(longs = {1L, 2L})
    @DisplayName("C-9 已有处理中工单：BIZ_ERROR「该订单已有处理中的售后工单」，insert 0 次")
    void createRejectsActiveTicket(long activeCount) {
        when(ticketMapper.countActiveByOrderNo(ORDER_NO)).thenReturn(activeCount);

        assertBizError(ResultCode.BIZ_ERROR, "该订单已有处理中的售后工单",
                () -> service.create(USER_ID, ORDER_NO, "REFUND", "质量问题"));

        verify(ticketMapper, times(1)).countActiveByOrderNo(ORDER_NO);
        verify(ticketMapper, never()).insert(any(AfterSaleTicket.class));
    }

    @Test
    @DisplayName("C-10 工单号撞号后成功：换号重试一次，返回第二个工单号")
    void createRetriesOnDuplicateTicketNo() {
        when(ticketNoGenerator.next()).thenReturn("T202612081200000001", "T202612081200000002");
        when(ticketMapper.insert(any(AfterSaleTicket.class)))
                .thenThrow(new DuplicateKeyException("uk_ticket_no"))
                .thenReturn(1);

        AfterSaleTicketService.TicketView view = service.create(USER_ID, ORDER_NO, "REFUND", "质量问题");

        assertEquals("T202612081200000002", view.ticketNo());
        verify(ticketNoGenerator, times(2)).next();
        verify(ticketMapper, times(2)).insert(any(AfterSaleTicket.class));
    }

    @Test
    @DisplayName("C-11 连续 3 次撞号：BIZ_ERROR「工单提交失败，请稍后重试」，重试 3 轮后放弃")
    void createGivesUpAfterThreeDuplicateTicketNos() {
        when(ticketMapper.insert(any(AfterSaleTicket.class)))
                .thenThrow(new DuplicateKeyException("uk_ticket_no"));

        assertBizError(ResultCode.BIZ_ERROR, "工单提交失败，请稍后重试",
                () -> service.create(USER_ID, ORDER_NO, "REFUND", "质量问题"));

        verify(ticketNoGenerator, times(3)).next();
        verify(ticketMapper, times(3)).insert(any(AfterSaleTicket.class));
    }

    @Test
    @DisplayName("C-12 非唯一键插入异常：原样抛出、不重试（只吞 DuplicateKeyException）")
    void createPropagatesNonDuplicateInsertFailure() {
        DataIntegrityViolationException failure = new DataIntegrityViolationException("merchant_id not null");
        when(ticketMapper.insert(any(AfterSaleTicket.class))).thenThrow(failure);

        DataIntegrityViolationException thrown = assertThrows(DataIntegrityViolationException.class,
                () -> service.create(USER_ID, ORDER_NO, "REFUND", "质量问题"));

        assertSame(failure, thrown);
        verify(ticketNoGenerator, times(1)).next();
        verify(ticketMapper, times(1)).insert(any(AfterSaleTicket.class));
    }

    @ParameterizedTest(name = "orderStatus={0}")
    @ValueSource(ints = {Order.PAID, Order.VERIFIED, Order.REFUNDING})
    @DisplayName("C-13 订单状态不参与校验：已支付/已核销/退款中都能提工单")
    void createIgnoresOrderStatus(int orderStatus) {
        when(orderMapper.selectByOrderNoForUpdate(USER_ID, ORDER_NO)).thenReturn(order(orderStatus));

        service.create(USER_ID, ORDER_NO, "OTHER", "其它问题");

        ArgumentCaptor<AfterSaleTicket> insertCaptor = ArgumentCaptor.forClass(AfterSaleTicket.class);
        verify(ticketMapper, times(1)).insert(insertCaptor.capture());
        assertEquals("OTHER", insertCaptor.getValue().getType());
        assertEquals(MERCHANT_ID, insertCaptor.getValue().getMerchantId());
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页：两条记录逐字段映射为 TicketView，8 个组件且不含内部字段")
    void listReturnsTicketViews() {
        AfterSaleTicket first = ticket("T202612081200000001", AfterSaleTicket.STATUS_RESOLVED);
        AfterSaleTicket second = ticket("T202612081200000002", AfterSaleTicket.STATUS_CLOSED);
        second.setAdminReply(null);
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<AfterSaleTicketService.TicketView> result = service.list(USER_ID, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(2, result.records().size());
        AfterSaleTicketService.TicketView firstView = result.records().get(0);
        assertEquals("T202612081200000001", firstView.ticketNo());
        assertEquals(ORDER_NO, firstView.orderNo());
        assertEquals(AfterSaleTicket.TYPE_REFUND, firstView.type());
        assertEquals("质量问题", firstView.reason());
        assertEquals(Integer.valueOf(AfterSaleTicket.STATUS_RESOLVED), firstView.status());
        assertEquals("已受理", firstView.adminReply());
        assertEquals(CREATED_AT, firstView.createdAt());
        assertEquals(UPDATED_AT, firstView.updatedAt());
        assertEquals(viewOf(second), result.records().get(1));
        assertNull(result.records().get(1).adminReply());
        assertEquals(List.of("ticketNo", "orderNo", "type", "reason", "status", "adminReply",
                        "createdAt", "updatedAt"),
                Arrays.stream(AfterSaleTicketService.TicketView.class.getRecordComponents())
                        .map(RecordComponent::getName)
                        .toList());
        verify(ticketMapper, times(1)).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-2 空页：records=[]、total=0、hasMore=false，不抛异常")
    void listReturnsEmptyPage() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<AfterSaleTicketService.TicketView> result = service.list(USER_ID, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
    }

    @Test
    @DisplayName("L-3 查询条件与排序：只按 user_id 过滤，created_at DESC,id DESC")
    void listFiltersByUserIdAndSorts() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(2, 10, 0, List.of()));

        service.list(USER_ID, pageQuery("2", "10"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<Wrapper<AfterSaleTicket>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ticketMapper, times(1)).selectPage(pageCaptor.capture(), wrapperCaptor.capture());
        assertEquals(2L, pageCaptor.getValue().getCurrent());
        assertEquals(10L, pageCaptor.getValue().getSize());
        AbstractWrapper<AfterSaleTicket, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "user_id"), () -> "应只过滤 user_id：" + where);
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertFalse(where.toUpperCase().contains("STATUS"), () -> "列表不按状态过滤：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 user_id：" + params);
        assertTrue(params.containsValue(USER_ID), () -> "user_id 应绑定 9：" + params);
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @MethodSource("pagingCases")
    @DisplayName("L-4 分页参数钳制：page<1→1、size>100→100、非数字→默认")
    void listClampsPaging(String page, String size, long expectedCurrent, long expectedSize) {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(expectedCurrent, expectedSize, 0, List.of()));

        PageResult<AfterSaleTicketService.TicketView> result = service.list(USER_ID, pageQuery(page, size));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(ticketMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
        assertEquals((int) expectedCurrent, result.page());
        assertEquals((int) expectedSize, result.size());
    }

    // ----------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 正常详情：工单号 trim 后查询，返回 8 字段视图")
    void detailReturnsTicketView() {
        AfterSaleTicket stored = ticket(TICKET_NO, AfterSaleTicket.STATUS_PROCESSING);
        when(ticketMapper.selectByTicketNoAndUser(TICKET_NO, USER_ID)).thenReturn(stored);

        AfterSaleTicketService.TicketView view = service.detail(USER_ID, " " + TICKET_NO + " ");

        assertEquals(viewOf(stored), view);
        assertEquals(Integer.valueOf(AfterSaleTicket.STATUS_PROCESSING), view.status());
        assertEquals("已受理", view.adminReply());
        verify(ticketMapper, times(1)).selectByTicketNoAndUser(TICKET_NO, USER_ID);
        verifyNoMoreInteractions(ticketMapper);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("D-2 工单号空白：PARAM_ERROR「缺少工单号」，不查库")
    void detailRejectsBlankTicketNo(String ticketNo) {
        assertBizError(ResultCode.PARAM_ERROR, "缺少工单号", () -> service.detail(USER_ID, ticketNo));

        verifyNoInteractions(ticketMapper);
    }

    @Test
    @DisplayName("D-3 工单号超长：PARAM_ERROR「工单号不正确」，不查库")
    void detailRejectsTooLongTicketNo() {
        assertBizError(ResultCode.PARAM_ERROR, "工单号不正确",
                () -> service.detail(USER_ID, "T".repeat(33)));

        verifyNoInteractions(ticketMapper);
    }

    @Test
    @DisplayName("D-4 工单不存在/不是本人：NOT_FOUND「工单不存在」")
    void detailRejectsMissingTicket() {
        when(ticketMapper.selectByTicketNoAndUser(TICKET_NO, USER_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "工单不存在", () -> service.detail(USER_ID, TICKET_NO));

        verify(ticketMapper, times(1)).selectByTicketNoAndUser(TICKET_NO, USER_ID);
    }

    // ----------------------------------------------------------- 状态与边界

    @Test
    @DisplayName("S-1 创建状态恒为待处理：只 insert/countActive，无任何 update")
    void createAlwaysWritesPendingStatus() {
        service.create(USER_ID, ORDER_NO, "REFUND", "质量问题");

        ArgumentCaptor<AfterSaleTicket> insertCaptor = ArgumentCaptor.forClass(AfterSaleTicket.class);
        verify(ticketMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(Integer.valueOf(0), insertCaptor.getValue().getStatus());
        verify(ticketMapper, times(1)).countActiveByOrderNo(ORDER_NO);
        verify(ticketMapper, never()).update(any(), any());
        verify(ticketMapper, never()).updateById(any(AfterSaleTicket.class));
        verifyNoMoreInteractions(ticketMapper);
    }

    @Test
    @DisplayName("S-2 历史工单不阻塞：active 计数为 0 时（历史 2/3 状态）照常创建")
    void createIgnoresClosedHistory() {
        when(ticketMapper.countActiveByOrderNo(ORDER_NO)).thenReturn(0L);

        AfterSaleTicketService.TicketView view = service.create(USER_ID, ORDER_NO, "REFUND", "质量问题");

        assertEquals(TICKET_NO, view.ticketNo());
        verify(ticketMapper, times(1)).insert(any(AfterSaleTicket.class));
    }

    @Test
    @DisplayName("S-3 事务注解边界：只有 create 带 @Transactional，list/detail 与类上都没有")
    void createIsTheOnlyTransactionalMethod() throws NoSuchMethodException {
        assertTrue(AfterSaleTicketService.class
                .getMethod("create", Long.class, String.class, String.class, String.class)
                .isAnnotationPresent(Transactional.class), "create 必须带 @Transactional");
        assertFalse(AfterSaleTicketService.class
                .getMethod("list", Long.class, PageQuery.class)
                .isAnnotationPresent(Transactional.class), "list 不应带事务");
        assertFalse(AfterSaleTicketService.class
                .getMethod("detail", Long.class, String.class)
                .isAnnotationPresent(Transactional.class), "detail 不应带事务");
        assertFalse(AfterSaleTicketService.class.isAnnotationPresent(Transactional.class), "事务只在 create 上");
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<AfterSaleTicket, ?, ?> detailOf(Wrapper<AfterSaleTicket> wrapper) {
        return (AbstractWrapper<AfterSaleTicket, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<AfterSaleTicket, ?, ?> wrapper) {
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

    private static Order order(int status) {
        Order order = new Order();
        order.setMerchantId(MERCHANT_ID);
        order.setStatus(status);
        return order;
    }

    private static AfterSaleTicket ticket(String ticketNo, int status) {
        AfterSaleTicket ticket = new AfterSaleTicket();
        ticket.setId(1L);
        ticket.setTicketNo(ticketNo);
        ticket.setUserId(USER_ID);
        ticket.setOrderNo(ORDER_NO);
        ticket.setMerchantId(MERCHANT_ID);
        ticket.setType(AfterSaleTicket.TYPE_REFUND);
        ticket.setReason("质量问题");
        ticket.setStatus(status);
        ticket.setAdminId(3L);
        ticket.setAdminReply("已受理");
        ticket.setCreatedAt(CREATED_AT);
        ticket.setUpdatedAt(UPDATED_AT);
        return ticket;
    }

    private static AfterSaleTicketService.TicketView viewOf(AfterSaleTicket ticket) {
        return new AfterSaleTicketService.TicketView(ticket.getTicketNo(), ticket.getOrderNo(), ticket.getType(),
                ticket.getReason(), ticket.getStatus(), ticket.getAdminReply(), ticket.getCreatedAt(),
                ticket.getUpdatedAt());
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<AfterSaleTicket> page(long current, long size, long total, List<AfterSaleTicket> records) {
        Page<AfterSaleTicket> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> orderNoLengthCases() {
        return Stream.of(
                Arguments.of("o".repeat(32), null),
                Arguments.of("o".repeat(33), "订单号不正确"));
    }

    private static Stream<Arguments> reasonLengthCases() {
        return Stream.of(
                Arguments.of("r".repeat(500), null),
                Arguments.of(" " + "r".repeat(500) + " ", null),
                Arguments.of("r".repeat(501), "售后原因最多 500 字"));
    }

    private static Stream<Arguments> pagingCases() {
        return Stream.of(
                Arguments.of("0", "1000", 1L, 100L),
                Arguments.of("abc", "xyz", 1L, 20L));
    }
}
