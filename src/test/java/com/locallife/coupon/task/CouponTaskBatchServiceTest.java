package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 定向发券批次服务的单元测试：库存预扣（reserve）与批次完成结算（done）。
 * <p>
 * 本类此前零覆盖，且没有业务异常/错误码/日志——可观测面只有返回值、Mapper 调用、入参 batch 的就地改写。
 * 矩阵重点锁：① reserve 以 DB 行（不是入参）判 ABANDONED/已预扣；② 「够则扣 want，不够退化为能扣多少扣多少」；
 * ③ done 的条件更新 `WHERE id AND status IN (0,1)` 与「0 行返回 false 且不回补」；④ released>0 才回补模板发行量。
 */
class CouponTaskBatchServiceTest {

    private static final Long BATCH_ID = 10L;
    private static final Long TEMPLATE_ID = 7L;
    private static final Long TASK_ID = 1L;

    private static final Pattern SET_PATTERN = Pattern.compile("(?<![\\w])([a-z_]+)=#\\{[^}]*?\\.(\\w+)}");

    private CouponTemplateMapper templateMapper;
    private CouponTaskBatchMapper batchMapper;
    private CouponTaskBatchService service;

    /**
     * done 会构造 LambdaUpdateWrapper&lt;CouponTaskBatch&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTaskBatchTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                CouponTaskBatch.class);
    }

    @BeforeEach
    void setUp() {
        templateMapper = mock(CouponTemplateMapper.class);
        batchMapper = mock(CouponTaskBatchMapper.class);
        service = new CouponTaskBatchService(templateMapper, batchMapper);
    }

    // ---------------------------------------------------------------- reserve

    @Test
    @DisplayName("R-1 足额预扣：扣 want、入参写 reservedCount/status=PROCESSING、updateById 1 次")
    void reserveTakesFullAmount() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(1);

        int reserved = service.reserve(batch, TEMPLATE_ID, 5);

        assertEquals(5, reserved);
        verify(templateMapper, times(1)).reserveIssuedCount(TEMPLATE_ID, 5);
        verify(templateMapper, never()).remainingCount(any());
        assertEquals(Integer.valueOf(5), batch.getReservedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.PROCESSING), batch.getStatus());
        ArgumentCaptor<CouponTaskBatch> updateCaptor = ArgumentCaptor.forClass(CouponTaskBatch.class);
        verify(batchMapper, times(1)).updateById(updateCaptor.capture());
        assertSame(batch, updateCaptor.getValue(), "回写的是入参实体");
    }

    @Test
    @DisplayName("R-2 批次已 ABANDONED：返回 0，不扣库存不写库，入参不被修改")
    void reserveSkipsAbandonedBatch() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.ABANDONED, 0));

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, 5));

        verifyNoInteractions(templateMapper);
        verify(batchMapper, never()).updateById(any(CouponTaskBatch.class));
        assertEquals(Integer.valueOf(0), batch.getReservedCount(), "入参保持旧值");
        assertEquals(Integer.valueOf(CouponTaskBatch.PENDING), batch.getStatus());
    }

    @Test
    @DisplayName("R-3 已预扣（DB reservedCount>0）：返回 DB 值，不重复扣、不写库、不改入参")
    void reserveIsIdempotentWhenAlreadyReserved() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PROCESSING, 3));

        assertEquals(3, service.reserve(batch, TEMPLATE_ID, 5));

        verifyNoInteractions(templateMapper);
        verify(batchMapper, never()).updateById(any(CouponTaskBatch.class));
        assertEquals(Integer.valueOf(0), batch.getReservedCount(), "幂等分支不回写入参");
        assertEquals(Integer.valueOf(CouponTaskBatch.PENDING), batch.getStatus());
    }

    @Test
    @DisplayName("R-4 want=0：不扣库存，但仍写 reserved=0 且置 PROCESSING")
    void reserveWritesProcessingForZeroWant() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, 0));

        verifyNoInteractions(templateMapper);
        assertEquals(Integer.valueOf(0), batch.getReservedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.PROCESSING), batch.getStatus());
        verify(batchMapper, times(1)).updateById(batch);
    }

    @Test
    @DisplayName("R-5 want 为负：同 want=0，仍写 PROCESSING/0")
    void reserveWritesProcessingForNegativeWant() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, -2));

        verifyNoInteractions(templateMapper);
        assertEquals(Integer.valueOf(CouponTaskBatch.PROCESSING), batch.getStatus());
        verify(batchMapper, times(1)).updateById(batch);
    }

    @Test
    @DisplayName("R-6 不足额但能部分预扣：先试 want 失败，再按 remaining 扣部分")
    void reserveFallsBackToPartialAmount() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(0);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(3);
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 3)).thenReturn(1);

        assertEquals(3, service.reserve(batch, TEMPLATE_ID, 5));

        verify(templateMapper, times(1)).reserveIssuedCount(TEMPLATE_ID, 5);
        verify(templateMapper, times(1)).reserveIssuedCount(TEMPLATE_ID, 3);
        verify(templateMapper, times(1)).remainingCount(TEMPLATE_ID);
        assertEquals(Integer.valueOf(3), batch.getReservedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.PROCESSING), batch.getStatus());
    }

    @Test
    @DisplayName("R-7 余额查询为 null：返回 0，不再尝试第二次预扣")
    void reserveReturnsZeroWhenRemainingNull() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(0);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(null);

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, 5));

        verify(templateMapper, times(1)).reserveIssuedCount(any(), anyInt());
        assertEquals(Integer.valueOf(0), batch.getReservedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.PROCESSING), batch.getStatus());
    }

    @Test
    @DisplayName("R-8 余额为 0：返回 0，不再尝试第二次预扣")
    void reserveReturnsZeroWhenRemainingZero() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(0);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(0);

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, 5));

        verify(templateMapper, times(1)).reserveIssuedCount(any(), anyInt());
        assertEquals(Integer.valueOf(0), batch.getReservedCount());
    }

    @Test
    @DisplayName("R-9 余额为负（脏数据）：max(0,...) 兜底为 0，不预扣")
    void reserveClampsNegativeRemaining() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(0);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(-5);

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, 5));

        verify(templateMapper, times(1)).reserveIssuedCount(any(), anyInt());
    }

    @Test
    @DisplayName("R-10 部分预扣被并发抢走：返回 0，仍写 0/PROCESSING")
    void reserveReturnsZeroWhenPartialTaken() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(batch(CouponTaskBatch.PENDING, 0));
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(0);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(3);
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 3)).thenReturn(0);

        assertEquals(0, service.reserve(batch, TEMPLATE_ID, 5));

        assertEquals(Integer.valueOf(0), batch.getReservedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.PROCESSING), batch.getStatus());
        verify(batchMapper, times(1)).updateById(batch);
    }

    @Test
    @DisplayName("R-11 批次行不存在（现状锁定）：仍扣模板库存，updateById 0 行、台账未记")
    void reserveDeductsStockEvenWhenRowMissing() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        when(batchMapper.selectById(BATCH_ID)).thenReturn(null);
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(1);
        when(batchMapper.updateById(any(CouponTaskBatch.class))).thenReturn(0);

        assertEquals(5, service.reserve(batch, TEMPLATE_ID, 5));

        verify(templateMapper, times(1)).reserveIssuedCount(TEMPLATE_ID, 5);
        ArgumentCaptor<CouponTaskBatch> updateCaptor = ArgumentCaptor.forClass(CouponTaskBatch.class);
        verify(batchMapper, times(1)).updateById(updateCaptor.capture());
        assertEquals(Integer.valueOf(5), updateCaptor.getValue().getReservedCount());
        assertEquals(Integer.valueOf(5), batch.getReservedCount(), "入参已被改写，但 DB 没有对应行");
    }

    @Test
    @DisplayName("R-12 batch.id 为 null：selectById(null)→null，照常扣库存并回写")
    void reserveToleratesNullBatchId() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PENDING, 0);
        batch.setId(null);
        when(templateMapper.reserveIssuedCount(TEMPLATE_ID, 5)).thenReturn(1);

        assertEquals(5, service.reserve(batch, TEMPLATE_ID, 5));

        verify(batchMapper, times(1)).selectById(null);
        verify(templateMapper, times(1)).reserveIssuedCount(TEMPLATE_ID, 5);
        verify(batchMapper, times(1)).updateById(batch);
    }

    // ------------------------------------------------------------------- done

    @Test
    @DisplayName("D-1 正常完成（有回补）：返回 true、退回收回的发行量、入参写 3 个字段")
    void doneMarksBatchAndReleasesStock() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PROCESSING, 5);
        when(batchMapper.update(isNull(), any())).thenReturn(1);
        when(templateMapper.releaseIssuedCount(TEMPLATE_ID, 2)).thenReturn(1);

        assertTrue(service.done(batch, TEMPLATE_ID, 8, 2));

        verify(batchMapper, times(1)).update(isNull(), any());
        verify(templateMapper, times(1)).releaseIssuedCount(TEMPLATE_ID, 2);
        assertEquals(Integer.valueOf(8), batch.getSuccessCount());
        assertEquals(Integer.valueOf(2), batch.getReleasedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.DONE), batch.getStatus());
    }

    @Test
    @DisplayName("D-2 完成但无回补（released=0）：不回补库存")
    void doneSkipsReleaseWhenNothingReleased() {
        when(batchMapper.update(isNull(), any())).thenReturn(1);

        assertTrue(service.done(batch(CouponTaskBatch.PROCESSING, 5), TEMPLATE_ID, 8, 0));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("D-3 条件更新 0 行：返回 false，不回补不改入参")
    void doneReturnsFalseWhenStatusNotEligible() {
        CouponTaskBatch batch = batch(CouponTaskBatch.DONE, 5);
        when(batchMapper.update(isNull(), any())).thenReturn(0);

        assertFalse(service.done(batch, TEMPLATE_ID, 8, 2));

        verifyNoInteractions(templateMapper);
        assertNull(batch.getSuccessCount(), "0 行时不回写入参");
        assertNull(batch.getReleasedCount());
        assertEquals(Integer.valueOf(CouponTaskBatch.DONE), batch.getStatus());
    }

    @Test
    @DisplayName("D-4 released 为负：不回补，入参 releasedCount=-1 原样写入")
    void doneKeepsNegativeReleasedWithoutReleasing() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PROCESSING, 5);
        when(batchMapper.update(isNull(), any())).thenReturn(1);

        assertTrue(service.done(batch, TEMPLATE_ID, 8, -1));

        verifyNoInteractions(templateMapper);
        assertEquals(Integer.valueOf(-1), batch.getReleasedCount());
    }

    @Test
    @DisplayName("D-5 wrapper 条件：WHERE id + status IN (0,1)，SET status/success_count/released_count")
    void doneUsesConditionalUpdateWrapper() {
        when(batchMapper.update(isNull(), any())).thenReturn(1);

        service.done(batch(CouponTaskBatch.PROCESSING, 5), TEMPLATE_ID, 8, 2);

        ArgumentCaptor<Wrapper<CouponTaskBatch>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(batchMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTaskBatch, ?, ?> wrapper =
                (AbstractWrapper<CouponTaskBatch, ?, ?>) wrapperCaptor.getValue();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertTrue(where.toUpperCase().contains("STATUS IN"),
                () -> "完成只能从 PENDING/PROCESSING 推进：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(params.containsValue(BATCH_ID), () -> "id 应绑定 10：" + params);
        assertTrue(params.containsValue(CouponTaskBatch.PENDING) && params.containsValue(CouponTaskBatch.PROCESSING),
                () -> "IN 应绑定 0/1：" + params);
        Map<String, Object> set = setValues(wrapper);
        assertEquals(Set.of("status", "success_count", "released_count"), set.keySet());
        assertEquals(CouponTaskBatch.DONE, set.get("status"));
        assertEquals(8, set.get("success_count"));
        assertEquals(2, set.get("released_count"));
    }

    @Test
    @DisplayName("D-6 success/released 为 0：返回 true，SET 全 0，无回补")
    void doneWritesZeroCounts() {
        when(batchMapper.update(isNull(), any())).thenReturn(1);

        assertTrue(service.done(batch(CouponTaskBatch.PENDING, 0), TEMPLATE_ID, 0, 0));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("D-7 回补被模板保护挡下：返回值被忽略，仍返回 true")
    void doneIgnoresReleaseAffectedRows() {
        when(batchMapper.update(isNull(), any())).thenReturn(1);
        when(templateMapper.releaseIssuedCount(TEMPLATE_ID, 3)).thenReturn(0);

        assertTrue(service.done(batch(CouponTaskBatch.PROCESSING, 5), TEMPLATE_ID, 8, 3));

        verify(templateMapper, times(1)).releaseIssuedCount(TEMPLATE_ID, 3);
    }

    @Test
    @DisplayName("D-8 batch.id 为 null：WHERE id = null → 0 行 → false，不 NPE")
    void doneToleratesNullBatchId() {
        CouponTaskBatch batch = batch(CouponTaskBatch.PROCESSING, 5);
        batch.setId(null);
        when(batchMapper.update(isNull(), any())).thenReturn(0);

        assertFalse(service.done(batch, TEMPLATE_ID, 1, 0));

        ArgumentCaptor<Wrapper<CouponTaskBatch>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(batchMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        assertNull(conditionValue((AbstractWrapper<CouponTaskBatch, ?, ?>) wrapperCaptor.getValue(), "id", "="));
    }

    @Test
    @DisplayName("D-9 重复完成（幂等）：第二次 0 行返回 false，不回补")
    void doneIsIdempotentOnRepeat() {
        CouponTaskBatch first = batch(CouponTaskBatch.PROCESSING, 5);
        CouponTaskBatch second = batch(CouponTaskBatch.DONE, 5);
        when(batchMapper.update(isNull(), any())).thenReturn(1, 0);
        when(templateMapper.releaseIssuedCount(TEMPLATE_ID, 2)).thenReturn(1);

        assertTrue(service.done(first, TEMPLATE_ID, 8, 2));
        assertFalse(service.done(second, TEMPLATE_ID, 8, 2));

        verify(templateMapper, times(1)).releaseIssuedCount(TEMPLATE_ID, 2);
    }

    @Test
    @DisplayName("D-10 大数值：success/released 原样 SET，回补按原值调用")
    void doneWritesLargeCounts() {
        when(batchMapper.update(isNull(), any())).thenReturn(1);
        when(templateMapper.releaseIssuedCount(TEMPLATE_ID, 999_999)).thenReturn(1);

        assertTrue(service.done(batch(CouponTaskBatch.PROCESSING, 5), TEMPLATE_ID, 1_000_000, 999_999));

        verify(templateMapper, times(1)).releaseIssuedCount(TEMPLATE_ID, 999_999);
    }

    // -------------------------------------------------------------- 事务/边界

    @Test
    @DisplayName("T-1 reserve 的 Mapper 异常：原样上抛，不转换")
    void reservePropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db");
        when(batchMapper.selectById(BATCH_ID)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.reserve(batch(CouponTaskBatch.PENDING, 0), TEMPLATE_ID, 5));

        assertSame(failure, thrown);
        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("T-2 done 的 Mapper 异常：原样上抛，不回补")
    void donePropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db");
        when(batchMapper.update(isNull(), any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.done(batch(CouponTaskBatch.PROCESSING, 5), TEMPLATE_ID, 8, 2));

        assertSame(failure, thrown);
        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("T-3 事务注解：reserve/done 都有 @Transactional，类上没有")
    void reserveAndDoneAreTransactional() throws NoSuchMethodException {
        assertTrue(CouponTaskBatchService.class
                .getMethod("reserve", CouponTaskBatch.class, Long.class, int.class)
                .isAnnotationPresent(Transactional.class), "reserve 必须带 @Transactional");
        assertTrue(CouponTaskBatchService.class
                .getMethod("done", CouponTaskBatch.class, Long.class, int.class, int.class)
                .isAnnotationPresent(Transactional.class), "done 必须带 @Transactional");
        assertFalse(CouponTaskBatchService.class.isAnnotationPresent(Transactional.class), "类上不加事务");
    }

    @Test
    @DisplayName("T-4 无业务异常（现状锁定）：负数/非法 id 只返回 0/false 或 NPE，不抛 BizException")
    void serviceNeverThrowsBizException() {
        when(batchMapper.selectById(BATCH_ID)).thenReturn(null);
        when(batchMapper.update(isNull(), any())).thenReturn(0);
        CouponTaskBatch nullIdBatch = batch(CouponTaskBatch.PROCESSING, 5);
        nullIdBatch.setId(null);

        assertDoesNotThrow(() -> service.reserve(batch(CouponTaskBatch.PENDING, 0), TEMPLATE_ID, -2));
        assertDoesNotThrow(() -> service.done(nullIdBatch, TEMPLATE_ID, 0, -1));
    }

    // ---------------------------------------------------------------- helpers

    private static CouponTaskBatch batch(Integer status, Integer reservedCount) {
        CouponTaskBatch batch = new CouponTaskBatch();
        batch.setId(BATCH_ID);
        batch.setTaskId(TASK_ID);
        batch.setBatchNo(0);
        batch.setStatus(status);
        batch.setReservedCount(reservedCount);
        return batch;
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

    /**
     * 把 {@code SET col=#{...MPGENVALn}} 解析成 列名 → 绑定值，避免依赖列顺序。
     */
    private static Map<String, Object> setValues(AbstractWrapper<CouponTaskBatch, ?, ?> wrapper) {
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        Matcher matcher = SET_PATTERN.matcher(wrapper.getSqlSet());
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        assertFalse(values.isEmpty(), () -> "未能解析 SET 子句：" + wrapper.getSqlSet());
        return values;
    }
}
