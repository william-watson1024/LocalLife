package com.locallife.coupon.task;

import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 非法行重写器的单元测试：先清旧数据、再按 500 条分批写入失败明细。
 * <p>
 * Worker 只负责把扫描结果交给它；批次边界、字段映射与事务注解都在这里锁定，避免删旧/写新顺序
 * 颠倒或批次切分错误。
 */
class CouponTaskInvalidRowWriterTest {

    private static final long TASK_ID = 100L;
    private static final long ROOT_ID = 100L;
    private static final long MERCHANT_ID = 5L;

    private CouponTaskFailMapper failMapper;
    private CouponTaskInvalidRowWriter writer;

    @BeforeEach
    void setUp() {
        failMapper = mock(CouponTaskFailMapper.class);
        writer = new CouponTaskInvalidRowWriter(failMapper);
    }

    @ParameterizedTest(name = "rows={0}")
    @MethodSource("emptyRowLists")
    @DisplayName("IR-1 空列表/null：只 deleteInvalid，不 insert")
    void rewriteWithoutRowsOnlyDeletes(List<CouponTaskExcelService.InvalidRow> rows) {
        writer.rewrite(task(), rows);

        verify(failMapper, times(1)).deleteInvalid(TASK_ID);
        verify(failMapper, never()).insertBatch(anyList());
    }

    @Test
    @DisplayName("IR-2 恰好 500 条：一次 insertBatch，size=500，无空批")
    void rewriteExactlyFiveHundredRows() {
        writer.rewrite(task(), invalidRows(500));

        ArgumentCaptor<List<CouponTaskFail>> batchCaptor = batchCaptor();
        verify(failMapper, times(1)).insertBatch(batchCaptor.capture());
        assertEquals(500, batchCaptor.getValue().size());
    }

    @Test
    @DisplayName("IR-3 501 条：两批 500 + 1")
    void rewriteSplitsBatchAtFiveHundred() {
        writer.rewrite(task(), invalidRows(501));

        ArgumentCaptor<List<CouponTaskFail>> batchCaptor = batchCaptor();
        verify(failMapper, times(2)).insertBatch(batchCaptor.capture());
        List<List<CouponTaskFail>> batches = batchCaptor.getAllValues();
        assertEquals(500, batches.get(0).size());
        assertEquals(1, batches.get(1).size());
    }

    @Test
    @DisplayName("IR-4 失败行字段：rowNo/inputValue 120 截断/reason/status/attemptCount")
    void rewriteMapsInvalidRowFields() {
        writer.rewrite(task(), List.of(
                new CouponTaskExcelService.InvalidRow(7, "abc"),
                new CouponTaskExcelService.InvalidRow(9, "x".repeat(130))));

        ArgumentCaptor<List<CouponTaskFail>> batchCaptor = batchCaptor();
        verify(failMapper, times(1)).insertBatch(batchCaptor.capture());
        List<CouponTaskFail> rows = batchCaptor.getValue();
        assertEquals(2, rows.size());
        CouponTaskFail first = rows.get(0);
        assertNotNull(first.getId());
        assertEquals(TASK_ID, first.getTaskId());
        assertEquals(ROOT_ID, first.getRootTaskId());
        assertEquals(MERCHANT_ID, first.getMerchantId());
        assertNull(first.getBatchNo());
        assertNull(first.getUserId());
        assertEquals(Integer.valueOf(7), first.getRowNo());
        assertEquals("abc", first.getInputValue());
        assertEquals(CouponTaskFail.INVALID_USER_ID, first.getReasonCode());
        assertEquals("用户 ID 格式错误", first.getReason());
        assertEquals(Integer.valueOf(1), first.getAttemptCount());
        assertEquals(Integer.valueOf(CouponTaskFail.OPEN), first.getStatus());
        CouponTaskFail second = rows.get(1);
        assertEquals(Integer.valueOf(9), second.getRowNo());
        assertEquals(120, second.getInputValue().length());
        assertEquals("x".repeat(120), second.getInputValue());
    }

    @Test
    @DisplayName("IR-5 rewrite 标注 @Transactional")
    void rewriteIsTransactional() throws NoSuchMethodException {
        Transactional annotation = CouponTaskInvalidRowWriter.class
                .getMethod("rewrite", CouponTask.class, List.class)
                .getAnnotation(Transactional.class);

        assertNotNull(annotation);
    }

    // ---------------------------------------------------------------- helpers

    private static CouponTask task() {
        CouponTask task = new CouponTask();
        task.setId(TASK_ID);
        task.setRootTaskId(ROOT_ID);
        task.setMerchantId(MERCHANT_ID);
        return task;
    }

    private static List<CouponTaskExcelService.InvalidRow> invalidRows(int count) {
        List<CouponTaskExcelService.InvalidRow> rows = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            rows.add(new CouponTaskExcelService.InvalidRow(i, "v" + i));
        }
        return rows;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<List<CouponTaskFail>> batchCaptor() {
        return ArgumentCaptor.forClass(List.class);
    }

    private static Stream<Arguments> emptyRowLists() {
        return Stream.of(
                Arguments.of((List<CouponTaskExcelService.InvalidRow>) null),
                Arguments.of(List.of()));
    }
}
