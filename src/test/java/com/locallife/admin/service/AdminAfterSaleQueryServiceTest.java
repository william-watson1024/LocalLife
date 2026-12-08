package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.support.AdminTicketRowAssembler;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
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
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端售后工单查询服务的单元测试：全量分页（status + keyword）与按工单号详情。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 校验顺序 status 先于 keyword；② 关键词三列 `ticket_no/order_no/reason`
 * 同括号 OR；③ 详情按工单号点查（`selectByTicketNo`，不是 selectById）+ trim；④ 本类不 new 行对象，
 * 返回值与 `AdminTicketRowAssembler.assemble` 的结果同一引用；⑤ 管理端全量口径（无 user_id/merchant_id 过滤）。
 */
class AdminAfterSaleQueryServiceTest {

    private static final String TICKET_NO = "T202612081200000001";
    private static final Long USER_ID = 7L;
    private static final Long MERCHANT_ID = 5L;
    private static final String ORDER_NO = "NO1";
    private static final String REASON = "质量问题";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 12, 0);

    private AfterSaleTicketMapper ticketMapper;
    private AdminTicketRowAssembler rowAssembler;
    private AdminAfterSaleQueryService service;
    private AdminAfterSaleService.AdminTicketRow fixedRow;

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
        rowAssembler = mock(AdminTicketRowAssembler.class);
        service = new AdminAfterSaleQueryService(ticketMapper, rowAssembler);
        fixedRow = row(TICKET_NO);
        when(rowAssembler.assemble(any())).thenReturn(List.of(fixedRow));
    }

    // -------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页无筛选：无 status/LIKE 条件，created_at/id 倒序，assemble 入参=page.records")
    void listReturnsRowsWithoutFilters() {
        AfterSaleTicket first = ticket(TICKET_NO);
        AfterSaleTicket second = ticket("T202612081200000002");
        Page<AfterSaleTicket> raw = page(1, 20, 2, List.of(first, second));
        when(ticketMapper.selectPage(any(), any())).thenReturn(raw);
        AdminAfterSaleService.AdminTicketRow secondRow = row("T202612081200000002");
        when(rowAssembler.assemble(any())).thenReturn(List.of(fixedRow, secondRow));

        PageResult<AdminAfterSaleService.AdminTicketRow> result = service.list(null, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(List.of(fixedRow, secondRow), result.records());
        assertSame(raw.getRecords(), capturedAssembleInput(), "assemble 收到的就是分页原列表");
        AbstractWrapper<AfterSaleTicket, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(hasCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词不应有 LIKE：" + where);
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-2 状态过滤：wrapper 含 status = ?(2)")
    void listFiltersByStatus() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(2, null, pageQuery("1", "20"));

        assertEquals(2, conditionValue(captureListWrapper(), "status", "="));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {0, 1, 2, 3})
    @DisplayName("L-3 合法状态：0/1/2/3 都放行并绑定对应值")
    void listAcceptsAllLegalStatuses(int status) {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(status, null, pageQuery("1", "20"));

        assertEquals(status, conditionValue(captureListWrapper(), "status", "="));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {4, -1})
    @DisplayName("L-4 非法状态：PARAM_ERROR「工单状态不正确」，不查库不组装")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "工单状态不正确",
                () -> service.list(status, null, pageQuery("1", "20")));

        verify(ticketMapper, never()).selectPage(any(), any());
        verify(rowAssembler, never()).assemble(any());
    }

    @Test
    @DisplayName("L-5 关键词 trim + 三列 OR：ticket_no/order_no/reason 各绑 %T2026%")
    void listMatchesKeywordAcrossThreeColumns() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(null, " T2026 ", pageQuery("1", "20"));

        AbstractWrapper<AfterSaleTicket, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(compact.contains("(TICKET_NOLIKE"), () -> "OR 组应以 ticket_no LIKE 开头：" + where);
        for (String column : List.of("ticket_no", "order_no", "reason")) {
            assertTrue(hasLike(where, column), () -> "应含 " + column + " LIKE：" + where);
        }
        for (String following : List.of("ORORDER_NOLIKE", "ORREASONLIKE")) {
            assertTrue(compact.contains(following), () -> "三列须 OR 串联，缺 " + following + "：" + where);
        }
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(3, params.values().stream().filter("%T2026%"::equals).count(),
                () -> "三列各绑一个 %T2026%：" + params);
        assertFalse(params.containsValue(" T2026 "), "不得下发未 trim 的关键词");
    }

    @ParameterizedTest(name = "keyword={0}")
    @MethodSource("blankKeywords")
    @DisplayName("L-6 空白关键词：不加 LIKE，仍只查一次")
    void listSkipsBlankKeyword(String keyword) {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(null, keyword, pageQuery("1", "20"));

        AbstractWrapper<AfterSaleTicket, ?, ?> wrapper = captureListWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("LIKE"),
                () -> "空白关键词不应加 LIKE：" + wrapper.getSqlSegment());
    }

    @Test
    @DisplayName("L-7 关键词超长：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list(null, "k".repeat(65), pageQuery("1", "20")));

        verify(ticketMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-8 校验顺序：状态先于关键词")
    void listValidatesStatusBeforeKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "工单状态不正确",
                () -> service.list(9, "k".repeat(65), pageQuery("1", "20")));

        verify(ticketMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-9 空页：records=[]、total=0、hasMore=false，assemble 1 次（空列表）")
    void listReturnsEmptyPage() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(rowAssembler.assemble(any())).thenReturn(List.of());

        PageResult<AdminAfterSaleService.AdminTicketRow> result = service.list(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        assertTrue(capturedAssembleInput().isEmpty());
    }

    @Test
    @DisplayName("L-10 records 为 null：不 NPE，返回空 records（assembler 内部判空）")
    void listToleratesNullRecords() {
        Page<AfterSaleTicket> raw = page(1, 20, 0, List.of());
        raw.setRecords(null);
        when(ticketMapper.selectPage(any(), any())).thenReturn(raw);
        when(rowAssembler.assemble(isNull())).thenReturn(List.of());

        PageResult<AdminAfterSaleService.AdminTicketRow> result = service.list(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertNull(capturedAssembleInput());
    }

    @Test
    @DisplayName("L-11 分页钳制：PageQuery(0,1000) 传出 Page 为 1/100")
    void listClampsPaging() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        service.list(null, null, pageQuery("0", "1000"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(ticketMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-11b query 为 null：NPE（query.toPage），不查库不组装")
    void listFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.list(null, null, null));

        verify(ticketMapper, never()).selectPage(any(), any());
        verify(rowAssembler, never()).assemble(any());
    }

    @Test
    @DisplayName("L-12 组装异常传播：原样抛出，不包装")
    void listPropagatesAssembleFailure() {
        IllegalStateException failure = new IllegalStateException("x");
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(ticket(TICKET_NO))));
        when(rowAssembler.assemble(any())).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.list(null, null, pageQuery("1", "20")));

        assertSame(failure, thrown);
    }

    // ------------------------------------------------------------------ detail

    @Test
    @DisplayName("D-1 详情正常：selectByTicketNo 1 次，assemble(List.of(ticket)).get(0)")
    void detailReturnsFirstRow() {
        AfterSaleTicket ticket = ticket(TICKET_NO);
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket);

        assertSame(fixedRow, service.detail(TICKET_NO));

        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        assertEquals(List.of(ticket), capturedAssembleInput());
        assertEquals(1, capturedAssembleInput().size());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("D-2 工单号空白：PARAM_ERROR「缺少工单号」，不查库")
    void detailRejectsBlankTicketNo(String ticketNo) {
        assertBizError(ResultCode.PARAM_ERROR, "缺少工单号", () -> service.detail(ticketNo));

        verify(ticketMapper, never()).selectByTicketNo(any());
    }

    @Test
    @DisplayName("D-3 工单号超长：PARAM_ERROR「工单号不正确」，不查库")
    void detailRejectsTooLongTicketNo() {
        assertBizError(ResultCode.PARAM_ERROR, "工单号不正确",
                () -> service.detail("T".repeat(33)));

        verify(ticketMapper, never()).selectByTicketNo(any());
    }

    @Test
    @DisplayName("D-4 工单号 trim：selectByTicketNo 收到 trim 后的值")
    void detailTrimsTicketNo() {
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(TICKET_NO));

        service.detail(" " + TICKET_NO + " ");

        ArgumentCaptor<String> noCaptor = ArgumentCaptor.forClass(String.class);
        verify(ticketMapper, times(1)).selectByTicketNo(noCaptor.capture());
        assertEquals(TICKET_NO, noCaptor.getValue());
    }

    @Test
    @DisplayName("D-5 工单不存在：NOT_FOUND「工单不存在」，不组装")
    void detailRejectsMissingTicket() {
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "工单不存在", () -> service.detail(TICKET_NO));

        verify(rowAssembler, never()).assemble(any());
    }

    @Test
    @DisplayName("D-6 工单号边界 32：放行并继续查库")
    void detailAccepts32CharTicketNo() {
        String ticketNo = "T".repeat(32);
        when(ticketMapper.selectByTicketNo(ticketNo)).thenReturn(ticket(ticketNo));

        assertSame(fixedRow, service.detail(ticketNo));
        verify(ticketMapper, times(1)).selectByTicketNo(ticketNo);
    }

    @Test
    @DisplayName("D-7 assembler 返回空列表（现状锁定）：.get(0) 抛 IndexOutOfBoundsException")
    void detailFailsWhenAssemblerReturnsEmpty() {
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(TICKET_NO));
        when(rowAssembler.assemble(any())).thenReturn(List.of());

        assertThrows(IndexOutOfBoundsException.class, () -> service.detail(TICKET_NO));
    }

    @Test
    @DisplayName("D-8 Mapper 异常传播：原样抛出，不包装")
    void detailPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db");
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.detail(TICKET_NO));

        assertSame(failure, thrown);
    }

    // ------------------------------------------------------------- 协作/契约

    @Test
    @DisplayName("C-1 行来自 assembler：list/detail 返回与 assemble 结果同一引用")
    void rowsComeFromAssembler() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(ticket(TICKET_NO))));
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(TICKET_NO));

        assertSame(fixedRow, service.list(null, null, pageQuery("1", "20")).records().get(0));
        assertSame(fixedRow, service.detail(TICKET_NO));
    }

    @Test
    @DisplayName("C-2 只读：ticketMapper 只有 selectPage/selectByTicketNo，无写库")
    void serviceIsReadOnly() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(TICKET_NO));

        service.list(null, null, pageQuery("1", "20"));
        service.detail(TICKET_NO);

        verify(ticketMapper, times(1)).selectPage(any(), any());
        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        verify(ticketMapper, never()).insert(any(AfterSaleTicket.class));
        verify(ticketMapper, never()).update(any(), any());
        verify(ticketMapper, never()).delete(any());
        verifyNoMoreInteractions(ticketMapper);
    }

    @Test
    @DisplayName("C-3 组装入参是原引用：assemble 收到 selectPage 的 Page.records")
    void assembleReceivesRawRecords() {
        List<AfterSaleTicket> records = List.of(ticket(TICKET_NO));
        Page<AfterSaleTicket> raw = page(1, 20, 1, records);
        when(ticketMapper.selectPage(any(), any())).thenReturn(raw);

        service.list(null, null, pageQuery("1", "20"));

        assertSame(records, capturedAssembleInput());
    }

    @Test
    @DisplayName("C-4 详情按工单号点查：用 selectByTicketNo，不用 selectById/selectOne")
    void detailUsesTicketNoLookup() {
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(TICKET_NO));

        service.detail(TICKET_NO);

        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        verify(ticketMapper, never()).selectById(any());
        verify(ticketMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("C-5 无归属过滤：wrapper 不含 user_id/merchant_id")
    void listHasNoOwnershipFilter() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(null, "质量问题", pageQuery("1", "20"));

        String where = captureListWrapper().getSqlSegment();
        assertFalse(hasCondition(where, "user_id"), () -> "管理端全量口径，无 user_id：" + where);
        assertFalse(hasCondition(where, "merchant_id"), () -> "管理端全量口径，无 merchant_id：" + where);
    }

    @Test
    @DisplayName("C-6 新 Page 承接分页：current/size/total/hasMore 原样保留")
    void listKeepsPagingMetadata() {
        when(ticketMapper.selectPage(any(), any())).thenReturn(page(2, 10, 35, List.of(ticket(TICKET_NO))));

        PageResult<AdminAfterSaleService.AdminTicketRow> result = service.list(null, null, pageQuery("2", "10"));

        assertEquals(2, result.page());
        assertEquals(10, result.size());
        assertEquals(35L, result.total());
        assertTrue(result.hasMore());
        assertEquals(1, result.records().size());
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<AfterSaleTicket, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<AfterSaleTicket>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ticketMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<AfterSaleTicket, ?, ?>) wrapperCaptor.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<AfterSaleTicket> capturedAssembleInput() {
        ArgumentCaptor<List<AfterSaleTicket>> captor = ArgumentCaptor.forClass(List.class);
        verify(rowAssembler, times(1)).assemble(captor.capture());
        return captor.getValue();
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

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AfterSaleTicket ticket(String ticketNo) {
        AfterSaleTicket ticket = new AfterSaleTicket();
        ticket.setId(1L);
        ticket.setTicketNo(ticketNo);
        ticket.setUserId(USER_ID);
        ticket.setOrderNo(ORDER_NO);
        ticket.setMerchantId(MERCHANT_ID);
        ticket.setType(AfterSaleTicket.TYPE_REFUND);
        ticket.setReason(REASON);
        ticket.setStatus(0);
        ticket.setCreatedAt(CREATED_AT);
        ticket.setUpdatedAt(CREATED_AT);
        return ticket;
    }

    private static AdminAfterSaleService.AdminTicketRow row(String ticketNo) {
        return new AdminAfterSaleService.AdminTicketRow(ticketNo, USER_ID, "小明", ORDER_NO, MERCHANT_ID,
                "老王饭店", AfterSaleTicket.TYPE_REFUND, REASON, 0, null, null, null, CREATED_AT, CREATED_AT);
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

    private static Stream<Arguments> blankKeywords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("   "));
    }
}
