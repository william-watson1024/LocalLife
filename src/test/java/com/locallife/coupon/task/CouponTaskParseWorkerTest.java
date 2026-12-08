package com.locallife.coupon.task;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 定向发券 Excel 解析 Worker 的单元测试：PARSING 生命周期、扫描统计、非法行分批、库存校验与投递。
 * <p>
 * Worker 没有事务也没有线程池：解析结果全靠 updateParsingStats/finishParsing/failParsing 的
 * status=7 条件推进，非法行“先删后分批插”又会先于统计落库。这里按 21 个规格测试点锁定每一步的
 * Mapper/Publisher 参数、计数与错误文案。
 */
class CouponTaskParseWorkerTest {

    private static final long TASK_ID = 100L;
    private static final long ROOT_ID = 100L;
    private static final long TEMPLATE_ID = 7L;
    private static final long MERCHANT_ID = 5L;

    private CouponTaskMapper taskMapper;
    private CouponTaskFailMapper failMapper;
    private CouponTemplateMapper templateMapper;
    private CouponTaskPublisher publisher;
    private CouponTaskParseScanner scanner;
    private CouponTaskParseWorker worker;

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        failMapper = mock(CouponTaskFailMapper.class);
        templateMapper = mock(CouponTemplateMapper.class);
        publisher = mock(CouponTaskPublisher.class);
        scanner = mock(CouponTaskParseScanner.class);
        worker = new CouponTaskParseWorker(taskMapper, failMapper, templateMapper, publisher, scanner);
    }

    // ---------------------------------------------------------------- PW-1..4

    @Test
    @DisplayName("PW-1 任务不存在：静默返回，扫描/失败表/模板/投递零交互")
    void parseIgnoresMissingTask() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(null);

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).selectById(TASK_ID);
        verifyNoInteractions(scanner, failMapper, templateMapper, publisher);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {CouponTask.PENDING, CouponTask.SUCCESS})
    @DisplayName("PW-2 任务不是 PARSING（PENDING/SUCCESS/null）：静默返回，不扫描")
    void parseIgnoresNonParsingTask(Integer status) {
        CouponTask task = parsingTask();
        task.setStatus(status);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);

        worker.parse(TASK_ID);

        verifyNoInteractions(scanner, failMapper, templateMapper, publisher);
    }

    @Test
    @DisplayName("PW-3 扫描抛 RuntimeException：failParsing 落「Excel 解析失败：boom」，不统计不投递")
    void parseFailsWhenScanThrows() {
        CouponTask task = parsingTask();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(scanner.scan(task)).thenThrow(new RuntimeException("boom"));

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).failParsing(TASK_ID, "Excel 解析失败：boom");
        verify(taskMapper, never()).updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(failMapper, templateMapper, publisher);
    }

    @Test
    @DisplayName("PW-4 扫描抛 BizException（文件缺失/格式错）：同样包装为「Excel 解析失败：...」")
    void parseWrapsScanBizException() {
        CouponTask task = parsingTask();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(scanner.scan(task)).thenThrow(new BizException(ResultCode.PARAM_ERROR,
                "Excel 读取失败，请确认第一个 sheet 首列是 userId"));

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).failParsing(TASK_ID,
                "Excel 解析失败：Excel 读取失败，请确认第一个 sheet 首列是 userId");
        verifyNoInteractions(failMapper, publisher);
        verify(taskMapper, never()).updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt());
    }

    // ---------------------------------------------------------------- PW-5..8

    @Test
    @DisplayName("PW-5 正常解析（无非法行）：deleteInvalid 一次、统计/finish/publish 全链路")
    void parseCompletesWithoutInvalidRows() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(50, 40, 5, 0, List.of()));

        worker.parse(TASK_ID);

        verify(failMapper, times(1)).deleteInvalid(TASK_ID);
        verify(failMapper, never()).insertBatch(anyList());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 50, 40, 5, 0);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 50, 40, 5, 0);
        verify(publisher, times(1)).publishExecute(task);
        verify(taskMapper, never()).failParsing(any(), anyString());

        InOrder ordered = inOrder(failMapper, taskMapper, publisher);
        ordered.verify(failMapper).deleteInvalid(TASK_ID);
        ordered.verify(taskMapper).updateParsingStats(TASK_ID, 50, 40, 5, 0);
        ordered.verify(taskMapper).finishParsing(TASK_ID, 50, 40, 5, 0);
        ordered.verify(publisher).publishExecute(task);
    }

    @Test
    @DisplayName("PW-6 非法行写入：deleteInvalid 一次、insertBatch 一批、字段与 120 截断")
    void parseRecordsInvalidRows() {
        CouponTask task = parsingTask();
        String longValue = "x".repeat(130);
        CouponTaskExcelService.ScanResult scan = new CouponTaskExcelService.ScanResult(
                3, 1, 0, 2, List.of(
                        new CouponTaskExcelService.InvalidRow(2, "abc"),
                        new CouponTaskExcelService.InvalidRow(5, longValue)));
        stubHappyPath(task, scan);

        worker.parse(TASK_ID);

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
        assertEquals(Integer.valueOf(2), first.getRowNo());
        assertEquals("abc", first.getInputValue());
        assertEquals(CouponTaskFail.INVALID_USER_ID, first.getReasonCode());
        assertEquals("用户 ID 格式错误", first.getReason());
        assertEquals(Integer.valueOf(1), first.getAttemptCount());
        assertEquals(Integer.valueOf(CouponTaskFail.OPEN), first.getStatus());
        CouponTaskFail second = rows.get(1);
        assertEquals(Integer.valueOf(5), second.getRowNo());
        assertEquals(120, second.getInputValue().length());
        assertEquals("x".repeat(120), second.getInputValue());
        verify(failMapper, times(1)).deleteInvalid(TASK_ID);
        InOrder ordered = inOrder(failMapper);
        ordered.verify(failMapper).deleteInvalid(TASK_ID);
        ordered.verify(failMapper).insertBatch(anyList());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 3, 1, 0, 2);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 3, 1, 0, 2);
        verify(publisher, times(1)).publishExecute(task);
    }

    @Test
    @DisplayName("PW-7 非法行 501 条：insertBatch 两批（500 + 1），统计 invalid=501")
    void parseBatchesInvalidRowsByFiveHundred() {
        CouponTask task = parsingTask();
        List<CouponTaskExcelService.InvalidRow> invalidRows = new ArrayList<>();
        for (int i = 1; i <= 501; i++) {
            invalidRows.add(new CouponTaskExcelService.InvalidRow(i, "v" + i));
        }
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(501, 0, 0, 501, invalidRows));

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskFail>> batchCaptor = batchCaptor();
        verify(failMapper, times(2)).insertBatch(batchCaptor.capture());
        List<List<CouponTaskFail>> batches = batchCaptor.getAllValues();
        assertEquals(500, batches.get(0).size());
        assertEquals(1, batches.get(1).size());
        InOrder ordered = inOrder(failMapper);
        ordered.verify(failMapper).deleteInvalid(TASK_ID);
        ordered.verify(failMapper, times(2)).insertBatch(anyList());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 501, 0, 0, 501);
    }

    @Test
    @DisplayName("PW-7b 恰好 500 条非法行：单批 500，不产生空批")
    void parseBatchesExactlyFiveHundredInvalidRows() {
        CouponTask task = parsingTask();
        List<CouponTaskExcelService.InvalidRow> invalidRows = new ArrayList<>();
        for (int i = 1; i <= 500; i++) {
            invalidRows.add(new CouponTaskExcelService.InvalidRow(i, "v" + i));
        }
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(500, 500, 0, 500, invalidRows));
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(1000);

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskFail>> batchCaptor = batchCaptor();
        verify(failMapper, times(1)).insertBatch(batchCaptor.capture());
        assertEquals(500, batchCaptor.getValue().size());
        InOrder ordered = inOrder(failMapper);
        ordered.verify(failMapper).deleteInvalid(TASK_ID);
        ordered.verify(failMapper).insertBatch(anyList());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 500, 500, 0, 500);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 500, 500, 0, 500);
    }

    @ParameterizedTest
    @MethodSource("emptyInvalidLists")
    @DisplayName("PW-8 invalidRowsList 为 null/空：只 deleteInvalid，不 insertBatch，后续正常")
    void parseWithoutInvalidRowsSkipsInsert(List<CouponTaskExcelService.InvalidRow> invalidRows) {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, invalidRows));

        worker.parse(TASK_ID);

        verify(failMapper, times(1)).deleteInvalid(TASK_ID);
        verify(failMapper, never()).insertBatch(anyList());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 10, 10, 0, 0);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 10, 10, 0, 0);
        verify(publisher, times(1)).publishExecute(task);
    }

    // --------------------------------------------------------------- PW-9..12

    @Test
    @DisplayName("PW-9 有效用户为 0：统计已落库，failParsing「请至少提交一个有效用户 ID」")
    void parseRejectsZeroValidUsers() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 0, 0, 10,
                List.of(new CouponTaskExcelService.InvalidRow(1, "bad"))));

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 10, 0, 0, 10);
        verify(taskMapper, times(1)).failParsing(TASK_ID, "请至少提交一个有效用户 ID");
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-10 库存为 null：failParsing「库存不足，当前剩余 0 张」")
    void parseRejectsNullStock() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(null);

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).failParsing(TASK_ID, "库存不足，当前剩余 0 张");
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-11 库存不足：failParsing「库存不足，当前剩余 9 张」")
    void parseRejectsInsufficientStock() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(9);

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).failParsing(TASK_ID, "库存不足，当前剩余 9 张");
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-12 扫描后被取消：二次检查直接返回，不写非法行不统计不投递")
    void parseStopsWhenTaskCancelledAfterScan() {
        CouponTask task = parsingTask();
        CouponTask cancelled = parsingTask();
        cancelled.setStatus(CouponTask.CANCELLED);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task).thenReturn(cancelled);
        when(scanner.scan(task)).thenReturn(new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));

        worker.parse(TASK_ID);

        verifyNoInteractions(failMapper, templateMapper, publisher);
        verify(taskMapper, never()).updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
    }

    // -------------------------------------------------------------- PW-13..16

    @Test
    @DisplayName("PW-13 统计落库前状态变化：updateParsingStats=0 直接返回，不校验库存不投递")
    void parseStopsWhenStatsUpdateMisses() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(1, 1, 0, 1,
                List.of(new CouponTaskExcelService.InvalidRow(1, "bad"))));
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(0);

        worker.parse(TASK_ID);

        verify(failMapper, times(1)).deleteInvalid(TASK_ID);
        verify(failMapper, times(1)).insertBatch(anyList());
        InOrder ordered = inOrder(failMapper);
        ordered.verify(failMapper).deleteInvalid(TASK_ID);
        ordered.verify(failMapper).insertBatch(anyList());
        verify(templateMapper, never()).remainingCount(TEMPLATE_ID);
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-14 finish 前状态变化：finishParsing=0 返回，不投递不 fail")
    void parseStopsWhenFinishMisses() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        when(taskMapper.finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(0);

        worker.parse(TASK_ID);

        verifyNoInteractions(publisher);
        verify(taskMapper, never()).failParsing(any(), anyString());
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 10, 10, 0, 0);
    }

    @Test
    @DisplayName("PW-15 投递抛异常：被吞掉，parse 不抛，finishParsing 已调用，任务保持 PENDING")
    void parseSwallowsPublishFailure() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        doThrow(new RuntimeException("mq down")).when(publisher).publishExecute(any());

        assertDoesNotThrow(() -> worker.parse(TASK_ID));

        verify(taskMapper, times(1)).finishParsing(TASK_ID, 10, 10, 0, 0);
        verify(publisher, times(1)).publishExecute(task);
    }

    @Test
    @DisplayName("PW-16 投递前重读为 null：不投递，parse 正常返回")
    void parseSkipsPublishWhenTaskReReadMissing() {
        CouponTask task = parsingTask();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task).thenReturn(task).thenReturn(null);
        when(scanner.scan(task)).thenReturn(new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        when(failMapper.deleteInvalid(TASK_ID)).thenReturn(1);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(100);
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);

        assertDoesNotThrow(() -> worker.parse(TASK_ID));

        verifyNoInteractions(publisher);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 10, 10, 0, 0);
    }

    // -------------------------------------------------------------- PW-17..21

    @Test
    @DisplayName("PW-17 同 JVM 重入同一 taskId：第二次直接返回，scan 只执行一次")
    void parseDeduplicatesConcurrentSameTask() {
        CouponTask task = parsingTask();
        CouponTaskExcelService.ScanResult scan = new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of());
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(failMapper.deleteInvalid(TASK_ID)).thenReturn(1);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(100);
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        CouponTaskParseWorker underTest = worker;
        doAnswer(invocation -> {
            underTest.parse(TASK_ID);
            return scan;
        }).when(scanner).scan(task);

        worker.parse(TASK_ID);

        verify(scanner, times(1)).scan(task);
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 10, 10, 0, 0);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 10, 10, 0, 0);
        verify(publisher, times(1)).publishExecute(task);

        // finally 必须移除 parsing 标记：同一 taskId 结束后可以再次解析
        worker.parse(TASK_ID);
        verify(scanner, times(2)).scan(task);
        verify(taskMapper, times(2)).updateParsingStats(TASK_ID, 10, 10, 0, 0);
        verify(taskMapper, times(2)).finishParsing(TASK_ID, 10, 10, 0, 0);
    }

    @Test
    @DisplayName("PW-18 主流程未捕获异常：failParsing「Excel 解析异常：db down」，不投递")
    void parseWrapsUncaughtException() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt()))
                .thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(() -> worker.parse(TASK_ID));

        verify(taskMapper, times(1)).failParsing(TASK_ID, "Excel 解析异常：db down");
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-19 异常消息为 null：failParsing「Excel 解析异常：未知错误」")
    void parseUsesUnknownErrorForNullMessage() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt()))
                .thenThrow(new RuntimeException((String) null));

        assertDoesNotThrow(() -> worker.parse(TASK_ID));

        verify(taskMapper, times(1)).failParsing(TASK_ID, "Excel 解析异常：未知错误");
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-20 扫描失败消息超长：failParsing 消息 240 截断且保留前缀")
    void parseTruncatesLongScanFailureMessage() {
        CouponTask task = parsingTask();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(scanner.scan(task)).thenThrow(new RuntimeException("x".repeat(300)));

        worker.parse(TASK_ID);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper, times(1)).failParsing(eq(TASK_ID), messageCaptor.capture());
        String message = messageCaptor.getValue();
        assertTrue(message.startsWith("Excel 解析失败："));
        assertEquals(240, message.length());
        assertEquals("Excel 解析失败：" + "x".repeat(240 - "Excel 解析失败：".length()), message);
    }

    @Test
    @DisplayName("PW-21 failParsing 返回 0：parse 不抛，不统计不 finish 不投递")
    void parseToleratesFailParsingCasMiss() {
        CouponTask task = parsingTask();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(scanner.scan(task)).thenThrow(new RuntimeException("boom"));
        when(taskMapper.failParsing(any(), anyString())).thenReturn(0);

        assertDoesNotThrow(() -> worker.parse(TASK_ID));

        verify(taskMapper, times(1)).failParsing(TASK_ID, "Excel 解析失败：boom");
        verify(taskMapper, never()).updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(failMapper, templateMapper, publisher);
    }

    @Test
    @DisplayName("PW-22 parse(null)：parsing.add(null) 抛 NPE（S3 当前契约）")
    void parseRejectsNullTaskId() {
        assertThrows(NullPointerException.class, () -> worker.parse(null));

        verifyNoInteractions(taskMapper, scanner, failMapper, templateMapper, publisher);
    }

    @Test
    @DisplayName("PW-23 非法行 value 为 null：照常写失败行，inputValue 保持 null")
    void parseAcceptsNullInvalidValue() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(1, 1, 0, 1,
                List.of(new CouponTaskExcelService.InvalidRow(1, null))));

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskFail>> batchCaptor = batchCaptor();
        verify(failMapper, times(1)).insertBatch(batchCaptor.capture());
        assertEquals(1, batchCaptor.getValue().size());
        assertNull(batchCaptor.getValue().get(0).getInputValue());
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 1, 1, 0, 1);
    }

    // ---------------------------------------------------------------- helpers

    private void stubHappyPath(CouponTask task, CouponTaskExcelService.ScanResult scan) {
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(scanner.scan(task)).thenReturn(scan);
        when(failMapper.deleteInvalid(TASK_ID)).thenReturn(1);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(100);
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.failParsing(any(), anyString())).thenReturn(1);
        when(failMapper.insertBatch(anyList())).thenReturn(1);
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<List<CouponTaskFail>> batchCaptor() {
        return ArgumentCaptor.forClass(List.class);
    }

    private static CouponTask parsingTask() {
        CouponTask task = new CouponTask();
        task.setId(TASK_ID);
        task.setRootTaskId(ROOT_ID);
        task.setMerchantId(MERCHANT_ID);
        task.setTemplateId(TEMPLATE_ID);
        task.setSourceFile("p.xlsx");
        task.setStatus(CouponTask.PARSING);
        return task;
    }

    private static Stream<Arguments> emptyInvalidLists() {
        return Stream.of(
                Arguments.of((List<CouponTaskExcelService.InvalidRow>) null),
                Arguments.of(List.of()));
    }
}
