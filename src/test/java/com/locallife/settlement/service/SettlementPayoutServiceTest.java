package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 结算打款状态记录的单元测试：0→1 条件更新、批量去重/上限/部分命中与 0 行的两种口径。
 * <p>
 * 打款状态是资金流的闸门：条件更新必须只碰「待打款」的行，批量入口还要把「已打款或不存在的条数」
 * 如实计入 skipped，而不是报错或按 IN 参数个数虚报。这里锁定 22 个规格测试点的返回记录、
 * 异常码/消息、Mapper 交互与 Wrapper 条件参数。
 */
class SettlementPayoutServiceTest {

    private MerchantSettlementMapper settlementMapper;
    private SettlementPayoutService service;

    /**
     * 纯单元测试不启动 Spring，MyBatis-Plus 解析 lambda 列名前必须先注册 MerchantSettlement 表元数据。
     */
    @BeforeAll
    static void initSettlementTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantSettlement.class);
    }

    @BeforeEach
    void setUp() {
        settlementMapper = mock(MerchantSettlementMapper.class);
        service = new SettlementPayoutService(settlementMapper);
    }

    // ---------------------------------------------------------------- pay

    @Test
    @DisplayName("P-1 正常打款：条件更新命中后按 id 回读并返回同一实体")
    void payReturnsReadBackSettlement() {
        MerchantSettlement paid = paidSettlement(1L);
        when(settlementMapper.update(isNull(), any())).thenReturn(1);
        when(settlementMapper.selectById(1L)).thenReturn(paid);

        MerchantSettlement result = service.pay(1L);

        assertSame(paid, result);
        InOrder ordered = inOrder(settlementMapper);
        ordered.verify(settlementMapper, times(1)).update(isNull(), any());
        ordered.verify(settlementMapper, times(1)).selectById(1L);
    }

    @Test
    @DisplayName("P-1b pay 与 payBatch 一样带事务：回读失败可整体回滚")
    void payIsTransactional() throws NoSuchMethodException {
        assertTrue(SettlementPayoutService.class.getMethod("pay", Long.class)
                .isAnnotationPresent(Transactional.class));
    }

    @Test
    @DisplayName("P-2 id 为 null：按参数错误拒绝，不查库")
    void payRejectsNullId() {
        assertBizError(ResultCode.PARAM_ERROR, "账单 id 不能为空", () -> service.pay(null));
        verifyNoInteractions(settlementMapper);
    }

    @Test
    @DisplayName("P-2b 账单不存在：0 行只报 BIZ_ERROR，绝不回读")
    void payFailsWhenNoRowUpdated() {
        when(settlementMapper.update(isNull(), any())).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "账单不存在或已打款", () -> service.pay(999L));

        verify(settlementMapper, times(1)).update(isNull(), any());
        verify(settlementMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("P-3 已打款重复点击：WHERE 带 status=0，0 行时报错且不回读")
    void payDoesNotTouchAlreadyPaidRow() {
        when(settlementMapper.update(isNull(), any())).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "账单不存在或已打款", () -> service.pay(1L));

        LambdaUpdateWrapper<MerchantSettlement> wrapper = captureUpdateWrapper();
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactCondition(where, "id"), "WHERE 必须按独立主键 id 定位，不能被 merchant_id 命中");
        assertTrue(where.contains("status"), "WHERE 必须限定 status = 0，避免覆盖已打款行");
        assertTrue(params.containsValue(1L));
        assertTrue(params.containsValue(MerchantSettlement.STATUS_UNPAID));
        verify(settlementMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("P-4 更新条件与赋值：WHERE id + status，SET status/paid_at/updated_at")
    void payBuildsConditionalUpdate() {
        when(settlementMapper.update(isNull(), any())).thenReturn(1);
        when(settlementMapper.selectById(1L)).thenReturn(paidSettlement(1L));

        service.pay(1L);

        LambdaUpdateWrapper<MerchantSettlement> wrapper = captureUpdateWrapper();
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactCondition(where, "id"), "WHERE 必须按独立主键 id 定位，不能被 merchant_id 命中");
        assertTrue(where.contains("status"));
        assertTrue(set.contains("status"), "SET 必须写入目标状态");
        assertTrue(set.contains("paid_at"), "SET 必须写入打款时间");
        assertTrue(set.contains("updated_at"), "SET 必须写入更新时间");
        assertTrue(params.containsValue(1L));
        assertTrue(params.containsValue(MerchantSettlement.STATUS_UNPAID));
        assertTrue(params.containsValue(MerchantSettlement.STATUS_PAID));
    }

    @Test
    @DisplayName("P-5 时间字段：paid_at 与 updated_at 非空、相等，且落在调用前后之间")
    void payUsesSingleNowForBothTimestamps() {
        when(settlementMapper.update(isNull(), any())).thenReturn(1);
        when(settlementMapper.selectById(1L)).thenReturn(paidSettlement(1L));

        LocalDateTime before = LocalDateTime.now();
        service.pay(1L);
        LocalDateTime after = LocalDateTime.now();

        List<LocalDateTime> timestamps = timestampsOf(captureUpdateWrapper().getParamNameValuePairs());
        assertEquals(2, timestamps.size(), "paid_at 与 updated_at 各一个时间参数");
        assertNotNull(timestamps.get(0));
        assertEquals(timestamps.get(0), timestamps.get(1), "两个时间字段必须共用同一个 now");
        assertFalse(timestamps.get(0).isBefore(before));
        assertFalse(timestamps.get(0).isAfter(after));
    }

    @ParameterizedTest(name = "affected={0}")
    @ValueSource(ints = {-1, 2})
    @DisplayName("P-6 影响行数非 0（>1 或负数，仅 mock）：仍按成功处理并回读，不报错")
    void payTreatsNonZeroRowCountAsSuccess(int affected) {
        MerchantSettlement paid = paidSettlement(1L);
        when(settlementMapper.update(isNull(), any())).thenReturn(affected);
        when(settlementMapper.selectById(1L)).thenReturn(paid);

        assertSame(paid, service.pay(1L));
        verify(settlementMapper, times(1)).selectById(1L);
    }

    @Test
    @DisplayName("P-7 回读为 null：抛 SYSTEM_ERROR 并随事务回滚，不返回成功空数据")
    void payFailsWhenReadBackMissing() {
        when(settlementMapper.update(isNull(), any())).thenReturn(1);
        when(settlementMapper.selectById(1L)).thenReturn(null);

        assertBizError(ResultCode.SYSTEM_ERROR, "账单状态回读失败", () -> service.pay(1L));
        verify(settlementMapper, times(1)).selectById(1L);
    }

    @Test
    @DisplayName("P-8 update 抛异常：原样传播，不回读")
    void payPropagatesUpdateFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(settlementMapper.update(isNull(), any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.pay(1L));

        assertSame(failure, thrown);
        verify(settlementMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("P-9 回读抛异常：原样传播（update 已发出）")
    void payPropagatesReadBackFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(settlementMapper.update(isNull(), any())).thenReturn(1);
        when(settlementMapper.selectById(1L)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.pay(1L));

        assertSame(failure, thrown);
        verify(settlementMapper, times(1)).update(isNull(), any());
    }

    // ------------------------------------------------------------ payBatch

    @Test
    @DisplayName("B-1 单条正常：返回 (1,0)，只 update 一次且不回读")
    void payBatchSingleId() {
        when(settlementMapper.update(isNull(), any())).thenReturn(1);

        SettlementPayoutService.PayBatchResult result = service.payBatch(List.of(1L));

        assertEquals(new SettlementPayoutService.PayBatchResult(1, 0), result);
        verify(settlementMapper, times(1)).update(isNull(), any());
        verify(settlementMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("B-2 部分已打款：命中 2 条时 skipped=1，不抛异常")
    void payBatchCountsPartiallyPaidAsSkipped() {
        when(settlementMapper.update(isNull(), any())).thenReturn(2);

        SettlementPayoutService.PayBatchResult result = service.payBatch(List.of(1L, 2L, 3L));

        assertEquals(new SettlementPayoutService.PayBatchResult(2, 1), result);
    }

    @Test
    @DisplayName("B-3 全部已打款/不存在：update 0 行返回 (0,3)，不抛异常")
    void payBatchAllSkippedWithoutException() {
        when(settlementMapper.update(isNull(), any())).thenReturn(0);

        SettlementPayoutService.PayBatchResult result = service.payBatch(List.of(1L, 2L, 3L));

        assertEquals(new SettlementPayoutService.PayBatchResult(0, 3), result);
    }

    @Test
    @DisplayName("B-4 null 列表：PARAM_ERROR(400)，不碰 Mapper")
    void payBatchRejectsNullList() {
        assertBizError(ResultCode.PARAM_ERROR, "请选择要打款的账单", () -> service.payBatch(null));

        verifyNoInteractions(settlementMapper);
    }

    @Test
    @DisplayName("B-5 空列表：同 null 列表的 PARAM_ERROR，不碰 Mapper")
    void payBatchRejectsEmptyList() {
        assertBizError(ResultCode.PARAM_ERROR, "请选择要打款的账单", () -> service.payBatch(List.of()));

        verifyNoInteractions(settlementMapper);
    }

    @Test
    @DisplayName("B-6 含 null 元素：PARAM_ERROR「账单 id 不能为空」，不碰 Mapper")
    void payBatchRejectsNullElement() {
        List<Long> ids = new ArrayList<>(List.of(1L, 2L));
        ids.add(1, null);

        assertBizError(ResultCode.PARAM_ERROR, "账单 id 不能为空", () -> service.payBatch(ids));

        verifyNoInteractions(settlementMapper);
    }

    @Test
    @DisplayName("B-7 重复 id 去重：IN 参数中每个 id 只出现一次，skipped 按去重数计算")
    void payBatchDeduplicatesIds() {
        List<Long> ids = new ArrayList<>(List.of(5L, 5L, 6L));
        when(settlementMapper.update(isNull(), any())).thenReturn(2);

        LocalDateTime before = LocalDateTime.now();
        SettlementPayoutService.PayBatchResult result = service.payBatch(ids);
        LocalDateTime after = LocalDateTime.now();

        assertEquals(new SettlementPayoutService.PayBatchResult(2, 0), result);
        assertEquals(List.of(5L, 5L, 6L), ids, "批量入口不能修改调用方传入的列表");
        LambdaUpdateWrapper<MerchantSettlement> wrapper = captureUpdateWrapper();
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactInCondition(where, "id"), "批量条件必须使用去重后的 id IN");
        assertTrue(where.contains("status"));
        assertTrue(set.contains("status"));
        assertTrue(set.contains("paid_at"));
        assertTrue(set.contains("updated_at"));
        assertTrue(params.containsValue(MerchantSettlement.STATUS_UNPAID));
        assertTrue(params.containsValue(MerchantSettlement.STATUS_PAID));
        List<LocalDateTime> timestamps = timestampsOf(params);
        assertEquals(2, timestamps.size(), "批量 SET 也需写入两个时间字段");
        assertNotNull(timestamps.get(0));
        assertEquals(timestamps.get(0), timestamps.get(1), "paid_at 与 updated_at 必须共用同一个 now");
        assertFalse(timestamps.get(0).isBefore(before));
        assertFalse(timestamps.get(0).isAfter(after));
        assertEquals(1, countLongValue(params, 5L), "重复的 5L 只能产生一个 IN 参数");
        assertEquals(1, countLongValue(params, 6L));
    }

    @Test
    @DisplayName("B-8 恰好 200 条：允许通过，paid=200、skipped=0")
    void payBatchAcceptsExactly200Ids() {
        when(settlementMapper.update(isNull(), any())).thenReturn(200);

        SettlementPayoutService.PayBatchResult result = service.payBatch(ids(1, 200));

        assertEquals(new SettlementPayoutService.PayBatchResult(200, 0), result);
        verify(settlementMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("B-9 201 条且全不同：PARAM_ERROR「单次最多批量打款 200 条账单」，不碰 Mapper")
    void payBatchRejectsMoreThan200Ids() {
        assertBizError(ResultCode.PARAM_ERROR, "单次最多批量打款 200 条账单",
                () -> service.payBatch(ids(1, 201)));

        verifyNoInteractions(settlementMapper);
    }

    @Test
    @DisplayName("B-10 原始 201 条但去重后 200：允许通过并返回 (200,0)")
    void payBatchAllows201WithDuplicateWithinLimit() {
        List<Long> ids = new ArrayList<>(ids(1, 200));
        ids.add(200L);
        when(settlementMapper.update(isNull(), any())).thenReturn(200);

        SettlementPayoutService.PayBatchResult result = service.payBatch(ids);

        assertEquals(new SettlementPayoutService.PayBatchResult(200, 0), result);
        verify(settlementMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("B-11 null 校验优先于 200 上限：201 条含 null 报「账单 id 不能为空」")
    void payBatchNullElementCheckedBeforeLimit() {
        List<Long> ids = new ArrayList<>(ids(1, 200));
        ids.add(null);

        assertBizError(ResultCode.PARAM_ERROR, "账单 id 不能为空", () -> service.payBatch(ids));

        verifyNoInteractions(settlementMapper);
    }

    @Test
    @DisplayName("B-12 Mapper 异常：原样传播")
    void payBatchPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(settlementMapper.update(isNull(), any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.payBatch(List.of(1L, 2L, 3L)));

        assertSame(failure, thrown);
    }

    @ParameterizedTest(name = "update={0}")
    @ValueSource(ints = {5, -1})
    @DisplayName("B-13 影响行数越界：抛 SYSTEM_ERROR，不按原样算术返回")
    void payBatchRejectsImpossibleRowCount(int affected) {
        when(settlementMapper.update(isNull(), any())).thenReturn(affected);

        BizException thrown = assertThrows(BizException.class,
                () -> service.payBatch(List.of(1L, 2L, 3L)));

        assertEquals(ResultCode.SYSTEM_ERROR.getCode(), thrown.getCode());
        assertTrue(thrown.getMessage().startsWith("批量打款影响行数异常"));
    }

    // ---------------------------------------------------------------- helpers

    private LambdaUpdateWrapper<MerchantSettlement> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<MerchantSettlement>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(settlementMapper, times(1)).update(isNull(), captor.capture());
        return (LambdaUpdateWrapper<MerchantSettlement>) captor.getValue();
    }

    /**
     * 断言 WHERE 中存在独立的 {@code column = ...} 条件，避免被 {@code merchant_id} 之类的子串误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=").matcher(where).find();
    }

    /**
     * 断言 WHERE 中存在独立的 {@code column IN (...)} 条件，避免被 {@code merchant_id IN} 之类的子串误命中。
     */
    private static boolean hasExactInCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+IN\\b").matcher(where).find();
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static MerchantSettlement settlement(long id) {
        MerchantSettlement settlement = new MerchantSettlement();
        settlement.setId(id);
        settlement.setStatus(MerchantSettlement.STATUS_UNPAID);
        return settlement;
    }

    private static MerchantSettlement paidSettlement(long id) {
        MerchantSettlement settlement = settlement(id);
        settlement.setStatus(MerchantSettlement.STATUS_PAID);
        settlement.setPaidAt(LocalDateTime.of(2026, 12, 8, 10, 0));
        return settlement;
    }

    private static List<Long> ids(int fromInclusive, int toInclusive) {
        return IntStream.rangeClosed(fromInclusive, toInclusive).mapToObj(Long::valueOf).toList();
    }

    private static List<LocalDateTime> timestampsOf(Map<String, Object> params) {
        return params.values().stream()
                .filter(LocalDateTime.class::isInstance)
                .map(LocalDateTime.class::cast)
                .toList();
    }

    private static long countLongValue(Map<String, Object> params, Long value) {
        return params.values().stream().filter(value::equals).count();
    }
}
