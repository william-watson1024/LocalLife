package com.locallife.coupon.task;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import org.junit.jupiter.api.AfterEach;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
 * 定向发券 Excel 解析 Worker 的单元测试：PARSING 生命周期、扫描统计、非法行交给重写器、库存校验与投递。
 * <p>
 * Worker 现在先抢解析锁，再把非法行整体交给 {@link CouponTaskInvalidRowWriter}；状态推进仍靠
 * updateParsingStats/finishParsing/failParsing 的 status=7 条件。这里按 21 个规格测试点 + 锁语义锁定
 * Mapper/Publisher/Progress/Writer 交互、计数与错误文案。
 */
class CouponTaskParseWorkerTest {

    private static final long TASK_ID = 100L;
    private static final long ROOT_ID = 100L;
    private static final long TEMPLATE_ID = 7L;
    private static final long MERCHANT_ID = 5L;

    private CouponTaskMapper taskMapper;
    private CouponTemplateMapper templateMapper;
    private CouponTaskPublisher publisher;
    private CouponTaskParseScanner scanner;
    private CouponTaskProgressService progress;
    private CouponTaskInvalidRowWriter invalidRowWriter;
    private CouponTaskParseWorker worker;

    private int expectedLocks = 1;
    private int expectedUnlocks = 1;

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        templateMapper = mock(CouponTemplateMapper.class);
        publisher = mock(CouponTaskPublisher.class);
        scanner = mock(CouponTaskParseScanner.class);
        progress = mock(CouponTaskProgressService.class);
        invalidRowWriter = mock(CouponTaskInvalidRowWriter.class);
        when(progress.tryParseLock(TASK_ID)).thenReturn(true);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(usableTemplate());
        worker = new CouponTaskParseWorker(
                taskMapper, templateMapper, publisher, scanner, progress, invalidRowWriter);
        expectedLocks = 1;
        expectedUnlocks = 1;
    }

    @AfterEach
    void verifyLockLifecycle() {
        verify(progress, times(expectedLocks)).tryParseLock(TASK_ID);
        verify(progress, times(expectedUnlocks)).unlockParse(TASK_ID);
    }

    // ---------------------------------------------------------------- PW-1..4

    @Test
    @DisplayName("PW-1 任务不存在：静默返回，扫描/模板/Writer/投递零交互")
    void parseIgnoresMissingTask() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(null);

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).selectById(TASK_ID);
        verifyNoInteractions(scanner, templateMapper, invalidRowWriter, publisher);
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

        verifyNoInteractions(scanner, templateMapper, invalidRowWriter, publisher);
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
        verifyNoInteractions(templateMapper, invalidRowWriter, publisher);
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
        verifyNoInteractions(publisher, invalidRowWriter);
        verify(taskMapper, never()).updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt());
    }

    // ---------------------------------------------------------------- PW-5..8

    @Test
    @DisplayName("PW-5 正常解析（无非法行）：Writer 收空列表、统计/finish/publish 全链路")
    void parseCompletesWithoutInvalidRows() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(50, 40, 5, 0, List.of()));

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor = rowsCaptor();
        verify(invalidRowWriter, times(1)).rewrite(eq(task), rowsCaptor.capture());
        assertTrue(rowsCaptor.getValue().isEmpty());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 50, 40, 5, 0);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 50, 40, 5, 0);
        verify(publisher, times(1)).publishExecute(task);
        verify(taskMapper, never()).failParsing(any(), anyString());

        InOrder ordered = inOrder(invalidRowWriter, taskMapper, publisher);
        ordered.verify(invalidRowWriter).rewrite(eq(task), any());
        ordered.verify(taskMapper).updateParsingStats(TASK_ID, 50, 40, 5, 0);
        ordered.verify(taskMapper).finishParsing(TASK_ID, 50, 40, 5, 0);
        ordered.verify(publisher).publishExecute(task);
    }

    @Test
    @DisplayName("PW-6 有非法行：rewrite 一次收到 2 行（字段/批次细节由 Writer 测试覆盖）")
    void parseRewritesInvalidRows() {
        CouponTask task = parsingTask();
        List<CouponTaskExcelService.InvalidRow> invalidRows = List.of(
                new CouponTaskExcelService.InvalidRow(2, "abc"),
                new CouponTaskExcelService.InvalidRow(5, "x".repeat(130)));
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(3, 1, 0, 2, invalidRows));

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor = rowsCaptor();
        verify(invalidRowWriter, times(1)).rewrite(eq(task), rowsCaptor.capture());
        assertEquals(2, rowsCaptor.getValue().size());
        assertEquals(Integer.valueOf(2), rowsCaptor.getValue().get(0).rowNo());
        assertEquals("abc", rowsCaptor.getValue().get(0).value());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 3, 1, 0, 2);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 3, 1, 0, 2);
        verify(publisher, times(1)).publishExecute(task);
    }

    @Test
    @DisplayName("PW-7 非法行 501 条：rewrite 一次收到全部 501 行，统计 invalid=501")
    void parseRewritesAllInvalidRows() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(501, 0, 0, 501, invalidRows(501)));

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor = rowsCaptor();
        verify(invalidRowWriter, times(1)).rewrite(eq(task), rowsCaptor.capture());
        assertEquals(501, rowsCaptor.getValue().size());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 501, 0, 0, 501);
    }

    @Test
    @DisplayName("PW-7b 恰好 500 条非法行：rewrite 一次收到 500 行")
    void parseRewritesExactlyFiveHundredInvalidRows() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(500, 500, 0, 500, invalidRows(500)));
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(1000);

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor = rowsCaptor();
        verify(invalidRowWriter, times(1)).rewrite(eq(task), rowsCaptor.capture());
        assertEquals(500, rowsCaptor.getValue().size());
        verify(taskMapper, times(1)).updateParsingStats(TASK_ID, 500, 500, 0, 500);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 500, 500, 0, 500);
    }

    @ParameterizedTest
    @MethodSource("emptyInvalidLists")
    @DisplayName("PW-8 invalidRowsList 为 null/空：Writer 照常收到 null/空列表")
    void parseWithoutInvalidRowsStillCallsWriter(List<CouponTaskExcelService.InvalidRow> invalidRows) {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, invalidRows));

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor = rowsCaptor();
        verify(invalidRowWriter, times(1)).rewrite(eq(task), rowsCaptor.capture());
        if (invalidRows == null) {
            assertNull(rowsCaptor.getValue());
        } else {
            assertTrue(rowsCaptor.getValue().isEmpty());
        }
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

        verifyNoInteractions(templateMapper, invalidRowWriter, publisher);
        verify(taskMapper, never()).updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
    }

    // -------------------------------------------------------------- PW-13..16

    @Test
    @DisplayName("PW-13 统计落库前状态变化：rewrite 已发生，updateParsingStats=0 直接返回")
    void parseStopsWhenStatsUpdateMisses() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(1, 1, 0, 1,
                List.of(new CouponTaskExcelService.InvalidRow(1, "bad"))));
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(0);

        worker.parse(TASK_ID);

        ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor = rowsCaptor();
        verify(invalidRowWriter, times(1)).rewrite(eq(task), rowsCaptor.capture());
        assertEquals(1, rowsCaptor.getValue().size());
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
    @DisplayName("PW-15 投递抛异常：被吞掉，parse 不抛，finishParsing 已调用")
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
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(100);
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);

        assertDoesNotThrow(() -> worker.parse(TASK_ID));

        verifyNoInteractions(publisher);
        verify(taskMapper, times(1)).finishParsing(TASK_ID, 10, 10, 0, 0);
    }

    // -------------------------------------------------------------- PW-17..23

    @Test
    @DisplayName("PW-17 解析锁已被占用：tryParseLock=false 直接返回，不扫描不查库")
    void parseSkipsWhenParseLockNotAcquired() {
        when(progress.tryParseLock(TASK_ID)).thenReturn(false);
        expectedUnlocks = 0;

        worker.parse(TASK_ID);

        verifyNoInteractions(taskMapper, scanner, templateMapper, invalidRowWriter, publisher);
    }

    @Test
    @DisplayName("PW-17b 锁释放后可再次解析：两次完整流程各扫描/统计/finish 一次")
    void parseCanRunAgainAfterLockReleased() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));

        worker.parse(TASK_ID);
        worker.parse(TASK_ID);

        verify(scanner, times(2)).scan(task);
        verify(taskMapper, times(2)).updateParsingStats(TASK_ID, 10, 10, 0, 0);
        verify(taskMapper, times(2)).finishParsing(TASK_ID, 10, 10, 0, 0);
        verify(publisher, times(2)).publishExecute(task);
        expectedLocks = 2;
        expectedUnlocks = 2;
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
        verifyNoInteractions(templateMapper, invalidRowWriter, publisher);
    }

    @Test
    @DisplayName("PW-22 parse(null)：tryParseLock 默认 false，直接返回，不扫描不碰 Mapper")
    void parseNullTaskIdReturnsWithoutDoingWork() {
        expectedLocks = 0;
        expectedUnlocks = 0;

        assertDoesNotThrow(() -> worker.parse(null));

        verify(progress, times(1)).tryParseLock(null);
        verifyNoInteractions(taskMapper, scanner, templateMapper, invalidRowWriter, publisher);
    }

    @Test
    @DisplayName("PW-23 抢解析锁抛异常：parse 原样抛出，不调用 failParsing")
    void parsePropagatesParseLockFailure() {
        RuntimeException failure = new RuntimeException("redis down");
        when(progress.tryParseLock(TASK_ID)).thenThrow(failure);
        expectedUnlocks = 0;

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> worker.parse(TASK_ID));

        assertSame(failure, thrown);
        verify(taskMapper, never()).failParsing(any(), anyString());
        verifyNoInteractions(scanner, templateMapper, invalidRowWriter, publisher);
    }

    // ---------------------------------------------------------------- helpers

    @Test
    @DisplayName("PW-24 模板已下架：failParsing「券模板不可用」，不 finish 不投递")
    void parseRejectsOffShelfTemplate() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        CouponTemplate offShelf = usableTemplate();
        offShelf.setStatus(0);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(offShelf);

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).failParsing(TASK_ID, "券模板不可用");
        verify(taskMapper, never()).finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("PW-25 模板已改成秒杀券（saleMode=2）：同样提前失败，不投递")
    void parseRejectsNonTargetedTemplate() {
        CouponTask task = parsingTask();
        stubHappyPath(task, new CouponTaskExcelService.ScanResult(10, 10, 0, 0, List.of()));
        CouponTemplate seckill = usableTemplate();
        seckill.setSaleMode(2);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(seckill);

        worker.parse(TASK_ID);

        verify(taskMapper, times(1)).failParsing(TASK_ID, "券模板不可用");
        verifyNoInteractions(publisher);
    }

    private void stubHappyPath(CouponTask task, CouponTaskExcelService.ScanResult scan) {
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(scanner.scan(task)).thenReturn(scan);
        when(templateMapper.remainingCount(TEMPLATE_ID)).thenReturn(100);
        when(taskMapper.updateParsingStats(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.finishParsing(any(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(1);
        when(taskMapper.failParsing(any(), anyString())).thenReturn(1);
    }

    private static CouponTemplate usableTemplate() {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setStatus(1);
        template.setSaleMode(3);
        return template;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<List<CouponTaskExcelService.InvalidRow>> rowsCaptor() {
        return ArgumentCaptor.forClass(List.class);
    }

    private static List<CouponTaskExcelService.InvalidRow> invalidRows(int count) {
        List<CouponTaskExcelService.InvalidRow> rows = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            rows.add(new CouponTaskExcelService.InvalidRow(i, "v" + i));
        }
        return rows;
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
