package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 定向发券续发/追问编排的单元测试：父任务状态门槛、子任务字段、库存/active 挡板与失败重试名单。
 * <p>
 * 这个服务没有事务，每次调用都会生成新的雪花子任务并投递；一旦字段继承错、起点算错或 active 挡板
 * 失效，就会重复发券或把库存打穿。这里按 24 个规格测试点锁定异常码/文案、子任务字段、Wrapper 条件
 * 与 insert → publish → update 的调用顺序。
 */
class CouponTaskFollowUpServiceTest {

    private static final long MERCHANT_ID = 5L;
    private static final long STAFF_ID = 9L;
    private static final long TEMPLATE_ID = 7L;
    private static final long PARENT_ID = 100L;
    private static final long ADMIN_ID = 900L;
    private static final Path SOURCE_PATH = Path.of("build/tmp/p.xlsx");

    private CouponTaskMapper taskMapper;
    private CouponTaskFailMapper failMapper;
    private CouponTaskBatchMapper batchMapper;
    private CouponTaskService taskService;
    private CouponTaskExcelService excelService;
    private CouponTaskPublisher publisher;
    private CouponTaskProperties properties;
    private CouponTaskFollowUpService service;

    @TempDir
    Path tempDir;

    /**
     * retryFailed 会构造 LambdaQueryWrapper&lt;CouponTaskFail&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTaskFailTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CouponTaskFail.class);
    }

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        failMapper = mock(CouponTaskFailMapper.class);
        batchMapper = mock(CouponTaskBatchMapper.class);
        taskService = mock(CouponTaskService.class);
        excelService = mock(CouponTaskExcelService.class);
        publisher = mock(CouponTaskPublisher.class);
        properties = new CouponTaskProperties();
        service = new CouponTaskFollowUpService(
                taskMapper, failMapper, batchMapper, taskService, excelService, publisher, properties);
    }

    // ------------------------------------------------------------ continueTask

    @Test
    @DisplayName("CT-1 正常继续发放：起点 6、子任务字段继承、insert 后 publish")
    void continueTaskCreatesChildFromBreakpoint() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        stubContinueScan(parent, new CouponTaskExcelService.ScanResult(50, 10, 1, 2, List.of()), 100);

        CouponTask child = service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID);

        assertContinueChild(child);
        assertEquals(Integer.valueOf(6), child.getStartRow());
        assertEquals(Integer.valueOf(5), child.getReadRow());
        assertEquals(Integer.valueOf(6), child.getResumeFromRow());
        assertEquals(Integer.valueOf(10), child.getTotalCount());
        assertEquals(Integer.valueOf(1), child.getDuplicateRows());
        assertEquals(Integer.valueOf(2), child.getInvalidRows());
        assertNull(child.getResumeFromBatch());
        verify(excelService, times(1)).scanFrom(SOURCE_PATH, 6, 100000);
        verifyInsertAndPublish(child);
    }

    @Test
    @DisplayName("CT-2 未完成批次回退：起点取 min(51,20)=20")
    void continueTaskRollsBackToUnfinishedBatch() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        parent.setReadRow(50);
        stubContinueScan(parent, new CouponTaskExcelService.ScanResult(50, 10, 0, 0, List.of()), 100);
        when(batchMapper.minUnfinishedFromRow(PARENT_ID)).thenReturn(20);

        CouponTask child = service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID);

        assertEquals(Integer.valueOf(20), child.getStartRow());
        assertEquals(Integer.valueOf(19), child.getReadRow());
        assertEquals(Integer.valueOf(20), child.getResumeFromRow());
        verify(excelService, times(1)).scanFrom(SOURCE_PATH, 20, 100000);
    }

    @Test
    @DisplayName("CT-3 批次起点早于父任务 startRow：起点抬到 10")
    void continueTaskNeverGoesBeforeParentStartRow() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        parent.setStartRow(10);
        parent.setReadRow(12);
        stubContinueScan(parent, new CouponTaskExcelService.ScanResult(50, 10, 0, 0, List.of()), 100);
        when(batchMapper.minUnfinishedFromRow(PARENT_ID)).thenReturn(3);

        CouponTask child = service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID);

        assertEquals(Integer.valueOf(10), child.getStartRow());
        assertEquals(Integer.valueOf(9), child.getReadRow());
        verify(excelService, times(1)).scanFrom(SOURCE_PATH, 10, 100000);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {CouponTask.SUCCESS, CouponTask.RUNNING, CouponTask.FAILED})
    @DisplayName("CT-4 父任务非中断态（含 null）：BIZ_ERROR「只有已中断的任务可以继续发放」")
    void continueTaskRejectsNonInterruptedParent(Integer status) {
        CouponTask parent = parent(status);
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent);

        assertBizError(ResultCode.BIZ_ERROR, "只有已中断的任务可以继续发放",
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(batchMapper, excelService, taskMapper, publisher);
    }

    @Test
    @DisplayName("CT-5 父任务不存在/跨商家：原样传播 NOT_FOUND「发券任务不存在」")
    void continueTaskPropagatesParentNotFound() {
        BizException notFound = new BizException(ResultCode.NOT_FOUND, "发券任务不存在");
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenThrow(notFound);

        BizException thrown = assertThrows(BizException.class,
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));

        assertEquals(ResultCode.NOT_FOUND.getCode(), thrown.getCode());
        assertEquals("发券任务不存在", thrown.getMessage());
        verifyNoInteractions(batchMapper, excelService, taskMapper, publisher);
    }

    @Test
    @DisplayName("CT-6 起点之后无有效用户：BIZ_ERROR「该位置之后没有可发放的用户」")
    void continueTaskRejectsEmptyScan() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        stubContinueScan(parent, new CouponTaskExcelService.ScanResult(0, 0, 0, 0, List.of()), 100);

        assertBizError(ResultCode.BIZ_ERROR, "该位置之后没有可发放的用户",
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verify(taskService, never()).remainingCount(TEMPLATE_ID);
        verifyNoInteractions(taskMapper, publisher);
    }

    @Test
    @DisplayName("CT-7 库存不足：null 按 0 显示，少于有效用户数时拒绝")
    void continueTaskRejectsInsufficientStock() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        stubContinueScan(parent, new CouponTaskExcelService.ScanResult(50, 10, 0, 0, List.of()), null);
        when(taskService.remainingCount(TEMPLATE_ID)).thenReturn(null, 9);

        assertBizError(ResultCode.BIZ_ERROR, "库存不足，当前剩余 0 张",
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));
        assertBizError(ResultCode.BIZ_ERROR, "库存不足，当前剩余 9 张",
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(taskMapper, publisher);
    }

    @Test
    @DisplayName("CT-8 券有执行中任务：BIZ_ERROR「该券有执行中的任务，请等待完成」，不 insert 不 publish")
    void continueTaskRejectsActiveTask() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        stubContinueScan(parent, new CouponTaskExcelService.ScanResult(50, 10, 0, 0, List.of()), 100);
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(1);

        assertBizError(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成",
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("CT-9 续传起点小于 1：PARAM_ERROR「续传行号必须从 1 开始」，不查模板/不扫描/不 insert")
    void continueTaskRejectsStartRowBelowOne() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        parent.setStartRow(0);
        parent.setReadRow(0);
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent);
        when(batchMapper.minUnfinishedFromRow(PARENT_ID)).thenReturn(-3);

        assertBizError(ResultCode.PARAM_ERROR, "续传行号必须从 1 开始",
                () -> service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verify(taskService, never()).requireOwnedTargetTemplate(any(), any());
        verifyNoInteractions(excelService, taskMapper, publisher);
    }

    // -------------------------------------------------------------- retryFailed

    @Test
    @DisplayName("RF-1 正常失败重试：去重名单落文件、子任务 FAILED_ONLY、insert 后 publish")
    void retryFailedCreatesFailedOnlyChild() {
        CouponTask parent = parent(CouponTask.PARTIAL_SUCCESS);
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent);
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1000L), fail(1001L)));
        stubRetryPublish(100);

        CouponTask child = service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID);

        assertEquals(CouponTask.RETRY_FAILED, child.getRetryMode());
        assertEquals("FAIL_LIST", child.getSourceType());
        assertTrue(child.getSourceFile().startsWith(String.valueOf(child.getId())));
        assertEquals(child.getId() + ".xlsx", child.getSourceFile());
        assertEquals(Integer.valueOf(2), child.getSourceTotalRows());
        assertEquals(Integer.valueOf(2), child.getTotalCount());
        assertEquals(Integer.valueOf(1), child.getStartRow());
        assertEquals(Integer.valueOf(0), child.getReadRow());
        assertNull(child.getResumeFromRow());
        assertNull(child.getResumeFromBatch());
        assertEquals("九月发券 失败重试", child.getTitle());
        assertEquals(STAFF_ID, child.getCreatedBy());
        assertEquals(Integer.valueOf(0), child.getDuplicateRows());
        assertEquals(Integer.valueOf(0), child.getInvalidRows());

        ArgumentCaptor<Path> fileCaptor = ArgumentCaptor.forClass(Path.class);
        ArgumentCaptor<List<Long>> usersCaptor = ArgumentCaptor.forClass(List.class);
        verify(excelService, times(1)).writeUserIds(fileCaptor.capture(), usersCaptor.capture());
        assertEquals(child.getId() + ".xlsx", fileCaptor.getValue().getFileName().toString());
        assertEquals(List.of(1000L, 1001L), usersCaptor.getValue());
        verify(excelService, never()).scanFrom(any(), anyInt(), anyInt());
        verifyInsertAndPublish(child);
    }

    @Test
    @DisplayName("RF-2 V1 引擎：BIZ_ERROR「V1 不支持失败重试」，不查失败行/不建文件")
    void retryFailedRejectsV1Engine() {
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent(CouponTask.FAILED));
        when(taskService.isV1()).thenReturn(true);

        assertBizError(ResultCode.BIZ_ERROR, "V1 不支持失败重试",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(failMapper, excelService, taskMapper, publisher);
        verify(taskService, never()).requireOwnedTargetTemplate(any(), any());
    }

    @Test
    @DisplayName("RF-3 没有 OPEN 失败行：BIZ_ERROR「没有可重试的失败用户」")
    void retryFailedRejectsEmptyFailList() {
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent(CouponTask.FAILED));
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of());

        assertBizError(ResultCode.BIZ_ERROR, "没有可重试的失败用户",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(excelService, taskMapper, publisher);
        verify(taskService, never()).requireOwnedTargetTemplate(any(), any());
        verify(taskService, never()).remainingCount(TEMPLATE_ID);
    }

    @Test
    @DisplayName("RF-4 失败行去重 + 上限探测：文件只写去重用户，查询条件含 OPEN/USER_ID NOT NULL/ORDER BY/LIMIT")
    void retryFailedDeduplicatesAndLimits() {
        CouponTask parent = parent(CouponTask.FAILED);
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent);
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1000L), fail(1000L), fail(1001L)));
        stubRetryPublish(100);

        CouponTask child = service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID);

        ArgumentCaptor<List<Long>> usersCaptor = ArgumentCaptor.forClass(List.class);
        verify(excelService, times(1)).writeUserIds(any(), usersCaptor.capture());
        assertEquals(List.of(1000L, 1001L), usersCaptor.getValue());
        assertEquals(Integer.valueOf(2), child.getSourceTotalRows());
        assertEquals(Integer.valueOf(2), child.getTotalCount());

        ArgumentCaptor<Wrapper<CouponTaskFail>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(failMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactCondition(wrapper.getSqlSegment(), "task_id"),
                "失败查询必须按独立 task_id 过滤，不能被 user_id 命中");
        assertEquals(2, params.size(), "只有 taskId 与 status 两个绑定参数");
        assertTrue(where.contains("STATUS"));
        assertTrue(where.contains("USER_ID IS NOT NULL"));
        assertTrue(where.contains("ORDER BY ID ASC"));
        assertTrue(where.contains("LIMIT 100001"), "多取一条用于判断是否超过上限");
        assertTrue(params.containsValue(PARENT_ID));
        assertTrue(params.containsValue(CouponTaskFail.OPEN));
    }

    @Test
    @DisplayName("RF-4b 失败行超过上限：BIZ_ERROR 提示分批，不写文件不建任务")
    void retryFailedRejectsTooManyFailedRows() {
        properties.setMaxUsers(2);
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent(CouponTask.FAILED));
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1L), fail(2L), fail(3L)));

        assertBizError(ResultCode.BIZ_ERROR, "失败用户过多，单次最多重试 2 条，请分批重试",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(excelService, taskMapper, publisher);
    }

    @Test
    @DisplayName("RF-5 库存不足：BIZ_ERROR「库存不足，当前剩余 1 张」，不建文件不 insert")
    void retryFailedRejectsInsufficientStock() {
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent(CouponTask.FAILED));
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1000L), fail(1001L)));
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(template());
        when(taskService.remainingCount(TEMPLATE_ID)).thenReturn(1);

        assertBizError(ResultCode.BIZ_ERROR, "库存不足，当前剩余 1 张",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(excelService, taskMapper, publisher);
    }

    @Test
    @DisplayName("RF-6 模板不可用/不归属：requireOwnedTargetTemplate 的异常原样传播")
    void retryFailedPropagatesTemplateErrors() {
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent(CouponTask.FAILED));
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1000L)));
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "优惠券不存在"))
                .thenThrow(new BizException(ResultCode.BIZ_ERROR, "该券当前不可发放"));

        assertBizError(ResultCode.NOT_FOUND, "优惠券不存在",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));
        assertBizError(ResultCode.BIZ_ERROR, "该券当前不可发放",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(excelService, taskMapper, publisher);
    }

    @Test
    @DisplayName("RF-7 生成名单 IO 失败：SYSTEM_ERROR「生成重试名单失败」，不写文件不 insert")
    void retryFailedWrapsFileCreationFailure() throws IOException {
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent(CouponTask.FAILED));
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1000L)));
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(template());
        when(taskService.remainingCount(TEMPLATE_ID)).thenReturn(100);
        Path storageAsFile = tempDir.resolve("storage-is-file");
        Files.createFile(storageAsFile);
        when(taskService.storageDir()).thenReturn(storageAsFile);

        assertBizError(ResultCode.SYSTEM_ERROR, "生成重试名单失败",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verifyNoInteractions(excelService, taskMapper, publisher);
    }

    @Test
    @DisplayName("RF-8 券有执行中任务：BIZ_ERROR「该券有执行中的任务，请等待完成」，不 insert 不 publish")
    void retryFailedRejectsActiveTask() {
        CouponTask parent = parent(CouponTask.FAILED);
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent);
        when(taskService.isV1()).thenReturn(false);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1000L)));
        stubRetryPublish(50);
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(1);
        doAnswer(invocation -> {
            Files.writeString(invocation.getArgument(0), "retry");
            return null;
        }).when(excelService).writeUserIds(any(), any());

        assertBizError(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成",
                () -> service.retryFailed(MERCHANT_ID, STAFF_ID, PARENT_ID));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verifyNoInteractions(publisher);
        ArgumentCaptor<Path> fileCaptor = ArgumentCaptor.forClass(Path.class);
        verify(excelService, times(1)).writeUserIds(fileCaptor.capture(), any());
        assertFalse(Files.exists(fileCaptor.getValue()), "insertAndPublish 失败后必须清理刚写出的名单");
    }

    // -------------------------------------------------------------- adminResume

    @Test
    @DisplayName("AR-1 按行定点续传：fromRow 优先，insert 前写入 createdBy 与续传行")
    void adminResumeCreatesChildFromRow() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        parent.setReadRow(7);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent);
        stubResumeScan(parent, new CouponTaskExcelService.ScanResult(50, 5, 0, 0, List.of()), 10);

        CouponTask child = service.adminResume(PARENT_ID, 50, null, ADMIN_ID);

        assertEquals(CouponTask.RETRY_RESUME, child.getRetryMode());
        assertEquals(Integer.valueOf(50), child.getStartRow());
        assertEquals(Integer.valueOf(49), child.getReadRow());
        assertEquals(Integer.valueOf(50), child.getResumeFromRow());
        assertNull(child.getResumeFromBatch());
        assertEquals("九月发券 定点续传", child.getTitle());
        assertEquals(Integer.valueOf(5), child.getTotalCount());
        assertEquals(ADMIN_ID, child.getCreatedBy());
        assertNotNull(child.getCreatedAt());
        verify(excelService, times(1)).scanFrom(SOURCE_PATH, 50, 100000);
        verify(batchMapper, never()).selectByTaskBatch(any(), anyInt());
        verifyInsertPublishOnly(child);
    }

    @Test
    @DisplayName("AR-2 按批次续传：批次起点优先于 fromRow，resumeFromBatch 在 insert 前写入")
    void adminResumeCreatesChildFromBatch() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent);
        when(batchMapper.selectByTaskBatch(PARENT_ID, 3)).thenReturn(batch(30));
        stubResumeScan(parent, new CouponTaskExcelService.ScanResult(50, 4, 0, 0, List.of()), 10);

        CouponTask child = service.adminResume(PARENT_ID, 50, 3, ADMIN_ID);

        assertEquals(Integer.valueOf(30), child.getStartRow());
        assertEquals(Integer.valueOf(30), child.getResumeFromRow());
        assertEquals(Integer.valueOf(3), child.getResumeFromBatch());
        verify(batchMapper, times(1)).selectByTaskBatch(PARENT_ID, 3);
        verify(excelService, times(1)).scanFrom(SOURCE_PATH, 30, 100000);
        verifyInsertPublishOnly(child);
    }

    @Test
    @DisplayName("AR-3 未给行/批次：沿用父任务断点 readRow+1")
    void adminResumeUsesParentBreakpoint() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        parent.setReadRow(7);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent);
        stubResumeScan(parent, new CouponTaskExcelService.ScanResult(50, 5, 0, 0, List.of()), 10);

        CouponTask child = service.adminResume(PARENT_ID, null, null, ADMIN_ID);

        assertEquals(Integer.valueOf(8), child.getStartRow());
        assertEquals(Integer.valueOf(7), child.getReadRow());
        assertEquals(Integer.valueOf(8), child.getResumeFromRow());
        assertNull(child.getResumeFromBatch());
    }

    @Test
    @DisplayName("AR-4 父任务不存在（含 parentId=null）：NOT_FOUND「发券任务不存在」")
    void adminResumeRejectsMissingParent() {
        when(taskMapper.selectById(PARENT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.adminResume(PARENT_ID, 50, null, ADMIN_ID));
        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.adminResume(null, 50, null, ADMIN_ID));

        verifyNoInteractions(batchMapper, excelService, publisher);
        verify(taskMapper, never()).insert(any(CouponTask.class));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {CouponTask.SUCCESS, CouponTask.RUNNING, CouponTask.PENDING,
            CouponTask.FAILED, CouponTask.CANCELLED})
    @DisplayName("AR-5 非已中断状态（SUCCESS/RUNNING/PENDING/FAILED/CANCELLED/null）：拒绝定点续传")
    void adminResumeRejectsForbiddenStatus(Integer status) {
        CouponTask parent = parent(status);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent);

        assertBizError(ResultCode.BIZ_ERROR, "当前状态不能定点续传",
                () -> service.adminResume(PARENT_ID, 50, null, ADMIN_ID));

        verifyNoInteractions(batchMapper, excelService, publisher);
        verify(taskMapper, never()).insert(any(CouponTask.class));
    }

    @Test
    @DisplayName("AR-6 指定批次不存在：BIZ_ERROR「批次不存在」，不扫描不 insert")
    void adminResumeRejectsMissingBatch() {
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent(CouponTask.INTERRUPTED));
        when(batchMapper.selectByTaskBatch(PARENT_ID, 3)).thenReturn(null);

        assertBizError(ResultCode.BIZ_ERROR, "批次不存在",
                () -> service.adminResume(PARENT_ID, 50, 3, ADMIN_ID));

        verifyNoInteractions(excelService, publisher);
        verify(taskMapper, never()).insert(any(CouponTask.class));
    }

    @Test
    @DisplayName("AR-7 指定位置后无有效用户：BIZ_ERROR「该位置之后没有可发放的用户」，不查库存")
    void adminResumeRejectsEmptyScan() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent);
        stubResumeScan(parent, new CouponTaskExcelService.ScanResult(50, 0, 0, 0, List.of()), 10);

        assertBizError(ResultCode.BIZ_ERROR, "该位置之后没有可发放的用户",
                () -> service.adminResume(PARENT_ID, 50, null, ADMIN_ID));

        verify(taskService, never()).remainingCount(TEMPLATE_ID);
        verify(taskMapper, never()).insert(any(CouponTask.class));
    }

    @Test
    @DisplayName("AR-8 券有执行中任务：BIZ_ERROR「该券有执行中的任务，请等待完成」，不 insert/update/publish")
    void adminResumeRejectsActiveTask() {
        CouponTask parent = parent(CouponTask.INTERRUPTED);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(parent);
        stubResumeScan(parent, new CouponTaskExcelService.ScanResult(50, 5, 0, 0, List.of()), 10);
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(1);

        assertBizError(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成",
                () -> service.adminResume(PARENT_ID, 50, null, ADMIN_ID));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(taskMapper, never()).updateById(any(CouponTask.class));
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("CT-10/AR-10 V1 引擎：continue 与 admin 的扫描上限都取 min(maxUsers, v1MaxUsers)=1000")
    void v1EngineCapsScanAtV1MaxUsers() {
        properties.setMaxUsers(100000);
        properties.setV1MaxUsers(1000);
        when(taskService.isV1()).thenReturn(true);

        CouponTask continueParent = parent(CouponTask.INTERRUPTED);
        stubContinueScan(continueParent, new CouponTaskExcelService.ScanResult(50, 10, 0, 0, List.of()), 100);
        service.continueTask(MERCHANT_ID, STAFF_ID, PARENT_ID);

        CouponTask resumeParent = parent(CouponTask.INTERRUPTED);
        when(taskMapper.selectById(PARENT_ID)).thenReturn(resumeParent);
        stubResumeScan(resumeParent, new CouponTaskExcelService.ScanResult(50, 5, 0, 0, List.of()), 10);
        service.adminResume(PARENT_ID, 50, null, ADMIN_ID);

        ArgumentCaptor<Integer> maxUsersCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(excelService, times(2)).scanFrom(eq(SOURCE_PATH), anyInt(), maxUsersCaptor.capture());
        assertEquals(List.of(1000, 1000), maxUsersCaptor.getAllValues());
    }

    // ---------------------------------------------------------------- helpers

    private void stubContinueScan(CouponTask parent, CouponTaskExcelService.ScanResult scan, Integer remaining) {
        when(taskService.detail(MERCHANT_ID, PARENT_ID)).thenReturn(parent);
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(template());
        when(taskService.pathOf(parent)).thenReturn(SOURCE_PATH);
        when(batchMapper.minUnfinishedFromRow(PARENT_ID)).thenReturn(null);
        when(excelService.scanFrom(any(Path.class), anyInt(), anyInt())).thenReturn(scan);
        when(taskService.remainingCount(TEMPLATE_ID)).thenReturn(remaining);
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(0);
        when(taskMapper.insert(any(CouponTask.class))).thenReturn(1);
    }

    private void stubRetryPublish(Integer remaining) {
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(template());
        when(taskService.remainingCount(TEMPLATE_ID)).thenReturn(remaining);
        when(taskService.storageDir()).thenReturn(tempDir);
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(0);
        when(taskMapper.insert(any(CouponTask.class))).thenReturn(1);
    }

    private void stubResumeScan(CouponTask parent, CouponTaskExcelService.ScanResult scan, Integer remaining) {
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(template());
        when(taskService.pathOf(parent)).thenReturn(SOURCE_PATH);
        when(excelService.scanFrom(any(Path.class), anyInt(), anyInt())).thenReturn(scan);
        when(taskService.remainingCount(TEMPLATE_ID)).thenReturn(remaining);
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(0);
        when(taskMapper.insert(any(CouponTask.class))).thenReturn(1);
    }

    private void verifyInsertAndPublish(CouponTask child) {
        ArgumentCaptor<CouponTask> insertCaptor = ArgumentCaptor.forClass(CouponTask.class);
        verify(taskMapper, times(1)).insert(insertCaptor.capture());
        assertSame(child, insertCaptor.getValue());
        ArgumentCaptor<CouponTask> publishCaptor = ArgumentCaptor.forClass(CouponTask.class);
        verify(publisher, times(1)).publishExecute(publishCaptor.capture());
        assertSame(child, publishCaptor.getValue());
        InOrder ordered = inOrder(taskMapper, publisher);
        ordered.verify(taskMapper).insert(any(CouponTask.class));
        ordered.verify(publisher).publishExecute(any(CouponTask.class));
    }

    private void verifyInsertPublishOnly(CouponTask child) {
        verifyInsertAndPublish(child);
        verify(taskMapper, never()).updateById(any(CouponTask.class));
    }

    private void assertContinueChild(CouponTask child) {
        assertAllChildBasics(child);
        assertEquals(CouponTask.RETRY_CONTINUE, child.getRetryMode());
        assertEquals("九月发券 继续发放", child.getTitle());
        assertEquals("EXCEL", child.getSourceType());
        assertEquals("p.xlsx", child.getSourceFile());
        assertEquals(Integer.valueOf(50), child.getSourceTotalRows());
        assertEquals(Integer.valueOf(3), child.getTemplateIssuedBefore());
        assertEquals(Integer.valueOf(0), child.getSuccessCount());
        assertEquals(Integer.valueOf(0), child.getFailedCount());
        assertEquals(STAFF_ID, child.getCreatedBy());
    }

    private void assertAllChildBasics(CouponTask child) {
        assertNotNull(child.getId());
        assertTrue(child.getId() > 0);
        assertEquals("CT" + child.getId(), child.getTaskNo());
        assertEquals(Long.valueOf(PARENT_ID), child.getRootTaskId());
        assertEquals(Long.valueOf(PARENT_ID), child.getParentTaskId());
        assertEquals(Long.valueOf(MERCHANT_ID), child.getMerchantId());
        assertEquals(Long.valueOf(TEMPLATE_ID), child.getTemplateId());
        assertEquals(Integer.valueOf(CouponTask.PENDING), child.getStatus());
        assertNotNull(child.getCreatedAt());
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<CouponTaskFail, ?, ?> detailOf(Wrapper<CouponTaskFail> wrapper) {
        return (AbstractWrapper<CouponTaskFail, ?, ?>) wrapper;
    }

    /**
     * 断言 WHERE 中存在独立的 {@code column = ...} 条件，避免 task_id 被 user_id 等子串误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static CouponTask parent(Integer status) {
        CouponTask task = new CouponTask();
        task.setId(PARENT_ID);
        task.setTaskNo("CT100");
        task.setRootTaskId(PARENT_ID);
        task.setMerchantId(MERCHANT_ID);
        task.setTemplateId(TEMPLATE_ID);
        task.setTitle("九月发券");
        task.setSourceType("EXCEL");
        task.setSourceFile("p.xlsx");
        task.setSourceTotalRows(50);
        task.setStartRow(1);
        task.setReadRow(5);
        task.setStatus(status);
        task.setTemplateIssuedBefore(3);
        return task;
    }

    private static CouponTemplate template() {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setMerchantId(MERCHANT_ID);
        template.setStatus(1);
        template.setSaleMode(3);
        return template;
    }

    private static CouponTaskFail fail(Long userId) {
        CouponTaskFail fail = new CouponTaskFail();
        fail.setTaskId(PARENT_ID);
        fail.setUserId(userId);
        fail.setStatus(CouponTaskFail.OPEN);
        return fail;
    }

    private static CouponTaskBatch batch(int fromRow) {
        CouponTaskBatch batch = new CouponTaskBatch();
        batch.setTaskId(PARENT_ID);
        batch.setBatchNo(3);
        batch.setFromRow(fromRow);
        return batch;
    }
}


