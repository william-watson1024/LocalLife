package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端售后工单处理服务的单元测试：改状态/回复的写入语义、校验顺序与回读。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 校验顺序「工单号 → 两者都 null → 状态值域 → 回复长度 → 存在性」；
 * ② 恒 SET `admin_id`（含 null）与 `updated_at`，`status`/`admin_reply` 只在入参非 null 时写；
 * ③ 回复空串/全空白 → **落 null 清空**（与 null=不修改 区分）；④ 状态机零约束（3→0 允许）；
 * ⑤ 影响行数被忽略、成功后走 `queryService.detail` 回读。
 */
class AdminAfterSaleServiceTest {

    private static final String TICKET_NO = "T202612081200000001";
    private static final Long ADMIN_ID = 900L;
    private static final Long USER_ID = 7L;
    private static final Long MERCHANT_ID = 5L;
    private static final String ORDER_NO = "NO1";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 12, 0);

    private static final Pattern SET_PATTERN = Pattern.compile("(?<![\\w])([a-z_]+)=#\\{[^}]*?\\.(\\w+)}");

    private AfterSaleTicketMapper ticketMapper;
    private AdminAfterSaleQueryService queryService;
    private AdminAfterSaleService service;
    private AdminAfterSaleService.AdminTicketRow row;

    /**
     * update 会构造 LambdaUpdateWrapper&lt;AfterSaleTicket&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initAfterSaleTicketTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                AfterSaleTicket.class);
    }

    @BeforeEach
    void setUp() {
        ticketMapper = mock(AfterSaleTicketMapper.class);
        queryService = mock(AdminAfterSaleQueryService.class);
        service = new AdminAfterSaleService(ticketMapper, queryService);
        row = row(1);
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(0));
        when(ticketMapper.update(isNull(), any())).thenReturn(1);
        when(queryService.detail(TICKET_NO)).thenReturn(row);
    }

    // ------------------------------------------------------------- 写入字段

    @Test
    @DisplayName("U-1 只改状态：SET admin_id/status/updated_at，不含 admin_reply")
    void publishesStatusWithoutReply() {
        AdminAfterSaleService.AdminTicketRow result = service.update(TICKET_NO, ADMIN_ID, 1, null);

        assertSame(row, result);
        AbstractWrapper<AfterSaleTicket, ?, ?> wrapper = capturePatch();
        Map<String, Object> set = setValues(wrapper);
        assertEquals(Set.of("admin_id", "status", "updated_at"), set.keySet());
        assertEquals(ADMIN_ID, set.get("admin_id"));
        assertEquals(1, set.get("status"));
        assertTrue(set.get("updated_at") instanceof LocalDateTime, "updated_at 必须由应用写时间");
        assertEquals(TICKET_NO, conditionValue(wrapper, "ticket_no", "="));
        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        verify(ticketMapper, times(1)).update(isNull(), any());
        verify(queryService, times(1)).detail(TICKET_NO);
    }

    @Test
    @DisplayName("U-2 只改回复：SET admin_id/admin_reply(trim)/updated_at，不含 status")
    void publishesReplyWithoutStatus() {
        service.update(TICKET_NO, ADMIN_ID, null, " 已联系用户 ");

        Map<String, Object> set = setValues(capturePatch());
        assertEquals(Set.of("admin_id", "admin_reply", "updated_at"), set.keySet());
        assertEquals("已联系用户", set.get("admin_reply"));
    }

    @Test
    @DisplayName("U-3 状态 + 回复：SET 同时含 status=2 与 admin_reply")
    void publishesStatusAndReply() {
        service.update(TICKET_NO, ADMIN_ID, 2, "已解决");

        Map<String, Object> set = setValues(capturePatch());
        assertEquals(Set.of("admin_id", "status", "admin_reply", "updated_at"), set.keySet());
        assertEquals(2, set.get("status"));
        assertEquals("已解决", set.get("admin_reply"));
    }

    @Test
    @DisplayName("U-4 清空回复（空串）：SET admin_reply=null，不是空串")
    void clearsReplyForEmptyString() {
        service.update(TICKET_NO, ADMIN_ID, null, "");

        Map<String, Object> set = setValues(capturePatch());
        assertTrue(set.containsKey("admin_reply"), "必须显式 SET 该列以清空：" + set);
        assertNull(set.get("admin_reply"));
        verify(ticketMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("U-5 清空回复（全空白）：同样落 null")
    void clearsReplyForBlankString() {
        service.update(TICKET_NO, ADMIN_ID, null, "   ");

        Map<String, Object> set = setValues(capturePatch());
        assertTrue(set.containsKey("admin_reply"));
        assertNull(set.get("admin_reply"));
    }

    @Test
    @DisplayName("U-6 不修改回复：adminReply=null 时 SET 不含 admin_reply")
    void keepsReplyWhenNull() {
        service.update(TICKET_NO, ADMIN_ID, 1, null);

        assertFalse(setValues(capturePatch()).containsKey("admin_reply"),
                "null 表示不修改，不能出现在 SET 里");
    }

    @Test
    @DisplayName("U-7 adminId 不校验：null 也会 SET admin_id=null")
    void writesNullAdminId() {
        service.update(TICKET_NO, null, 1, null);

        Map<String, Object> set = setValues(capturePatch());
        assertTrue(set.containsKey("admin_id"), "恒写 admin_id（可为 null）：" + set);
        assertNull(set.get("admin_id"));
    }

    @ParameterizedTest(name = "currentStatus={0}, targetStatus={1}")
    @MethodSource("statusTransitionCases")
    @DisplayName("U-8 状态机零约束：0/1/2/3 任意目标（含 3→0 回退）都直写")
    void writesAnyStatusWithoutMigrationCheck(Integer currentStatus, int targetStatus) {
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(ticket(currentStatus));

        assertSame(row, service.update(TICKET_NO, ADMIN_ID, targetStatus, null));

        assertEquals(targetStatus, setValues(capturePatch()).get("status"));
    }

    @Test
    @DisplayName("U-9 updated_at 取服务端 now：落在调用前后区间")
    void stampsUpdatedAtWithNow() {
        LocalDateTime before = LocalDateTime.now();
        service.update(TICKET_NO, ADMIN_ID, 1, null);
        LocalDateTime after = LocalDateTime.now();

        Object value = setValues(capturePatch()).get("updated_at");
        assertTrue(value instanceof LocalDateTime, () -> "updated_at 应为时间：" + value);
        LocalDateTime updatedAt = (LocalDateTime) value;
        assertFalse(updatedAt.isBefore(before), () -> "updated_at 应取调用时刻：" + updatedAt);
        assertFalse(updatedAt.isAfter(after), () -> "updated_at 应取调用时刻：" + updatedAt);
    }

    @Test
    @DisplayName("U-10 返回回读结果：与 detail 同一引用，且入参是 trim 后工单号")
    void returnsDetailResult() {
        AdminAfterSaleService.AdminTicketRow result = service.update(" " + TICKET_NO + " ", ADMIN_ID, 1, null);

        assertSame(row, result);
        ArgumentCaptor<String> noCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryService, times(1)).detail(noCaptor.capture());
        assertEquals(TICKET_NO, noCaptor.getValue());
        ArgumentCaptor<String> selectCaptor = ArgumentCaptor.forClass(String.class);
        verify(ticketMapper, times(1)).selectByTicketNo(selectCaptor.capture());
        assertEquals(TICKET_NO, selectCaptor.getValue(), "存在性查询也用 trim 后的工单号");
    }

    // ------------------------------------------------------------- 校验/异常

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("V-1 工单号空白：PARAM_ERROR「缺少工单号」，三处协作者 0 次")
    void rejectsBlankTicketNo(String ticketNo) {
        assertBizError(ResultCode.PARAM_ERROR, "缺少工单号",
                () -> service.update(ticketNo, ADMIN_ID, 1, null));

        verifyNoInteractions(ticketMapper, queryService);
    }

    @Test
    @DisplayName("V-2 工单号超长：PARAM_ERROR「工单号不正确」，不查库")
    void rejectsTooLongTicketNo() {
        assertBizError(ResultCode.PARAM_ERROR, "工单号不正确",
                () -> service.update("T".repeat(33), ADMIN_ID, 1, null));

        verifyNoInteractions(ticketMapper, queryService);
    }

    @Test
    @DisplayName("V-3 工单号 trim：存在性查询与 WHERE 都用 trim 后的值")
    void trimsTicketNoEverywhere() {
        service.update(" " + TICKET_NO + " ", ADMIN_ID, 1, null);

        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        assertEquals(TICKET_NO, conditionValue(capturePatch(), "ticket_no", "="));
    }

    @Test
    @DisplayName("V-4 两者都不传：PARAM_ERROR「请提供要修改的内容」，不查库不 update")
    void rejectsEmptyPatch() {
        assertBizError(ResultCode.PARAM_ERROR, "请提供要修改的内容",
                () -> service.update(TICKET_NO, ADMIN_ID, null, null));

        verifyNoInteractions(ticketMapper, queryService);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {4, -1})
    @DisplayName("V-5 非法状态：PARAM_ERROR「工单状态不正确」，不查库")
    void rejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "工单状态不正确",
                () -> service.update(TICKET_NO, ADMIN_ID, status, null));

        verifyNoInteractions(ticketMapper, queryService);
    }

    @Test
    @DisplayName("V-6 回复超长：PARAM_ERROR「回复内容最多 1000 字」，不查库")
    void rejectsTooLongReply() {
        assertBizError(ResultCode.PARAM_ERROR, "回复内容最多 1000 字",
                () -> service.update(TICKET_NO, ADMIN_ID, null, "k".repeat(1001)));

        verifyNoInteractions(ticketMapper, queryService);
    }

    @Test
    @DisplayName("V-7 回复 1000 边界：放行，SET 该 1000 字符串")
    void acceptsReplyAtLimit() {
        String reply = "k".repeat(1000);

        service.update(TICKET_NO, ADMIN_ID, null, reply);

        Object stored = setValues(capturePatch()).get("admin_reply");
        assertTrue(stored instanceof String, () -> "admin_reply 应为字符串：" + stored);
        assertEquals(1000, ((String) stored).length());
        assertEquals(reply, stored);
    }

    @Test
    @DisplayName("V-8 工单不存在：NOT_FOUND「工单不存在」，不 update 不回读")
    void rejectsMissingTicket() {
        when(ticketMapper.selectByTicketNo(TICKET_NO)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "工单不存在",
                () -> service.update(TICKET_NO, ADMIN_ID, 1, null));

        verify(ticketMapper, never()).update(any(), any());
        verify(queryService, never()).detail(any());
    }

    @ParameterizedTest(name = "case={3}")
    @MethodSource("validationOrderCases")
    @DisplayName("V-9 校验顺序锁定：工单号 → 两者都 null → 状态 → 回复长度 → 存在性")
    void validatesInDocumentedOrder(String ticketNo, Integer status, String reply, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.update(ticketNo, ADMIN_ID, status, reply));

        verifyNoInteractions(ticketMapper, queryService);
    }

    @Test
    @DisplayName("V-10 回读抛异常：原样上抛，update 已执行 1 次")
    void propagatesDetailFailure() {
        BizException failure = new BizException(ResultCode.NOT_FOUND, "工单不存在");
        when(queryService.detail(TICKET_NO)).thenThrow(failure);

        BizException thrown = assertThrows(BizException.class,
                () -> service.update(TICKET_NO, ADMIN_ID, 1, null));

        assertSame(failure, thrown);
        verify(ticketMapper, times(1)).update(isNull(), any());
    }

    // ------------------------------------------------------------- 协作/契约

    @Test
    @DisplayName("C-1 回读走查询服务：selectByTicketNo/update/detail 各 1 次")
    void readsBackThroughQueryService() {
        service.update(TICKET_NO, ADMIN_ID, 1, null);

        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        verify(ticketMapper, times(1)).update(isNull(), any());
        verify(queryService, times(1)).detail(TICKET_NO);
        verifyNoMoreInteractions(queryService);
    }

    @Test
    @DisplayName("C-2 影响行数被忽略：update→0 仍返回回读行")
    void ignoresZeroAffectedRows() {
        when(ticketMapper.update(isNull(), any())).thenReturn(0);

        assertSame(row, service.update(TICKET_NO, ADMIN_ID, 1, null));
        verify(queryService, times(1)).detail(TICKET_NO);
    }

    @Test
    @DisplayName("C-3 wrapper 形状：WHERE ticket_no；SET 含 admin_id/status/updated_at，第一实参 null")
    void patchWrapperShape() {
        service.update(TICKET_NO, ADMIN_ID, 2, null);

        AbstractWrapper<AfterSaleTicket, ?, ?> wrapper = capturePatch();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "ticket_no"), () -> "WHERE 应只按 ticket_no：" + where);
        Map<String, Object> set = setValues(wrapper);
        assertTrue(set.containsKey("admin_id") && set.containsKey("status") && set.containsKey("updated_at"),
                () -> "SET 缺列：" + set);
        assertEquals(1, paramsOf(wrapper).size() - set.size(), () -> "WHERE 只应绑定 ticket_no：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("C-4 写路径只用 selectByTicketNo + update：无 insert/delete")
    void onlyUsesOwnedMapperMethods() {
        service.update(TICKET_NO, ADMIN_ID, 1, null);

        verify(ticketMapper, times(1)).selectByTicketNo(TICKET_NO);
        verify(ticketMapper, times(1)).update(isNull(), any());
        verify(ticketMapper, never()).insert(any(AfterSaleTicket.class));
        verify(ticketMapper, never()).delete(any());
        verifyNoMoreInteractions(ticketMapper);
    }

    @Test
    @DisplayName("C-5 事务注解：update 有 @Transactional，类上没有")
    void updateIsTransactional() throws NoSuchMethodException {
        assertTrue(AdminAfterSaleService.class
                .getMethod("update", String.class, Long.class, Integer.class, String.class)
                .isAnnotationPresent(Transactional.class), "update 必须带 @Transactional");
        assertFalse(AdminAfterSaleService.class.isAnnotationPresent(Transactional.class), "类上不加事务");
    }

    @ParameterizedTest(name = "case={3}")
    @MethodSource("statusReplyCombinations")
    @DisplayName("C-6 状态与回复组合：只回复/只状态/状态+清空回复三种都通过")
    void acceptsStatusReplyCombinations(Integer status, String reply, Set<String> expectedSet, String caseName) {
        service.update(TICKET_NO, ADMIN_ID, status, reply);

        Map<String, Object> set = setValues(capturePatch());
        assertTrue(set.keySet().containsAll(expectedSet), () -> "SET 缺列：" + set);
        if (status == null) {
            assertFalse(set.containsKey("status"), "未传状态不应 SET");
        } else {
            assertEquals(status, set.get("status"));
        }
        if (reply == null) {
            assertFalse(set.containsKey("admin_reply"), "null 回复不应 SET");
        } else if (reply.isBlank()) {
            assertTrue(set.containsKey("admin_reply"), "空白回复应 SET 以清空");
            assertNull(set.get("admin_reply"));
        } else {
            assertEquals(reply.trim(), set.get("admin_reply"));
        }
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<AfterSaleTicket, ?, ?> capturePatch() {
        ArgumentCaptor<Wrapper<AfterSaleTicket>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ticketMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        return (AbstractWrapper<AfterSaleTicket, ?, ?>) wrapperCaptor.getValue();
    }

    /**
     * 把 {@code SET col=#{...MPGENVALn}} 解析成 列名 → 绑定值，避免依赖列顺序。
     */
    private static Map<String, Object> setValues(AbstractWrapper<AfterSaleTicket, ?, ?> wrapper) {
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        Matcher matcher = SET_PATTERN.matcher(wrapper.getSqlSet());
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        assertFalse(values.isEmpty(), () -> "未能解析 SET 子句：" + wrapper.getSqlSet());
        return values;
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

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AfterSaleTicket ticket(Integer status) {
        AfterSaleTicket ticket = new AfterSaleTicket();
        ticket.setId(1L);
        ticket.setTicketNo(TICKET_NO);
        ticket.setUserId(USER_ID);
        ticket.setOrderNo(ORDER_NO);
        ticket.setMerchantId(MERCHANT_ID);
        ticket.setType(AfterSaleTicket.TYPE_REFUND);
        ticket.setReason("质量问题");
        ticket.setStatus(status);
        ticket.setCreatedAt(CREATED_AT);
        ticket.setUpdatedAt(CREATED_AT);
        return ticket;
    }

    private static AdminAfterSaleService.AdminTicketRow row(Integer status) {
        return new AdminAfterSaleService.AdminTicketRow(TICKET_NO, USER_ID, "小明", ORDER_NO, MERCHANT_ID,
                "老王饭店", AfterSaleTicket.TYPE_REFUND, "质量问题", status, ADMIN_ID, "运营小明", "已解决",
                CREATED_AT, CREATED_AT);
    }

    private static Stream<Arguments> statusTransitionCases() {
        return Stream.of(
                Arguments.of(0, 0),
                Arguments.of(0, 1),
                Arguments.of(1, 2),
                Arguments.of(2, 3),
                Arguments.of(3, 0));
    }

    private static Stream<Arguments> validationOrderCases() {
        return Stream.of(
                Arguments.of("", null, null, "缺少工单号"),
                Arguments.of(TICKET_NO, null, null, "请提供要修改的内容"),
                Arguments.of(TICKET_NO, 4, "k".repeat(1001), "工单状态不正确"));
    }

    private static Stream<Arguments> statusReplyCombinations() {
        return Stream.of(
                Arguments.of(null, "x", Set.of("admin_id", "admin_reply", "updated_at"), "只回复"),
                Arguments.of(1, null, Set.of("admin_id", "status", "updated_at"), "只状态"),
                Arguments.of(1, "", Set.of("admin_id", "status", "admin_reply", "updated_at"), "状态+清空回复"));
    }
}
