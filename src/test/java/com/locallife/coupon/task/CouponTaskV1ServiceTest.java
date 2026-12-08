package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.support.CouponNotificationPort;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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
 * 定向发券 V1 逐条执行的单元测试：状态 CAS、逐行发券分支、库存回补、取消采样与终态落库。
 * <p>
 * V1 没有事务，每行独立提交：入口的 markRunning CAS 决定是否执行，行内用户/限领/库存/写券任一分支
 * 都可能改变 success/failed 与库存补偿，出口的 finish/fail 又会被取消/异常路径覆盖。这里按 24 个
 * 规格测试点锁定 Mapper/Stock/Excel 交互与落库参数。
 */
class CouponTaskV1ServiceTest {

    private static final long TASK_ID = 100L;
    private static final long ROOT_ID = 100L;
    private static final long TEMPLATE_ID = 7L;
    private static final long MERCHANT_ID = 5L;
    private static final long USER_ID = 1000L;
    private static final Path EXCEL_PATH = Path.of("build/tmp/x.xlsx");

    private CouponTaskMapper taskMapper;
    private CouponTemplateMapper templateMapper;
    private UserCouponMapper userCouponMapper;
    private UserMapper userMapper;
    private CouponTaskExcelService excelService;
    private CouponTaskStockService stockService;
    private CouponTaskService taskService;
    private CouponNotificationPort couponNotifications;
    private CouponTaskV1Service service;

    /**
     * reachedLimit 会构造 LambdaQueryWrapper&lt;UserCoupon&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initUserCouponTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), UserCoupon.class);
    }

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        templateMapper = mock(CouponTemplateMapper.class);
        userCouponMapper = mock(UserCouponMapper.class);
        userMapper = mock(UserMapper.class);
        excelService = mock(CouponTaskExcelService.class);
        stockService = mock(CouponTaskStockService.class);
        taskService = mock(CouponTaskService.class);
        couponNotifications = mock(CouponNotificationPort.class);
        service = new CouponTaskV1Service(taskMapper, templateMapper, userCouponMapper, userMapper,
                excelService, stockService, taskService, couponNotifications);
    }

    // ---------------------------------------------------------------- EX-1..4

    @Test
    @DisplayName("EX-1 taskId 不存在：静默返回，不抢执行权/不查模板/不读 Excel")
    void executeIgnoresMissingTask() {
        when(taskMapper.selectById(isNull())).thenReturn(null);

        service.execute(null);

        verify(taskMapper, times(1)).selectById(isNull());
        verify(taskMapper, never()).markRunning(any());
        verifyNoInteractions(templateMapper, stockService, excelService);
    }

    @ParameterizedTest(name = "status={0}")
    @org.junit.jupiter.params.provider.ValueSource(ints = {CouponTask.SUCCESS, CouponTask.CANCELLED,
            CouponTask.INTERRUPTED})
    @DisplayName("EX-2 已终态任务：静默返回，不调用 markRunning")
    void executeIgnoresTerminalTask(int status) {
        CouponTask task = pendingTask(1, 1, 0);
        task.setStatus(status);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);

        service.execute(TASK_ID);

        verify(taskMapper, never()).markRunning(any());
        verifyNoInteractions(templateMapper, stockService, excelService);
    }

    @Test
    @DisplayName("EX-3 CAS 抢执行权失败：静默返回，不查模板/不 ensure/不读 Excel")
    void executeStopsWhenMarkRunningCasMisses() {
        CouponTask task = pendingTask(1, 1, 0);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(taskMapper.markRunning(TASK_ID)).thenReturn(0);

        service.execute(TASK_ID);

        verifyNoInteractions(templateMapper, stockService, excelService);
    }

    @ParameterizedTest(name = "template={0}")
    @MethodSource("unusableTemplates")
    @DisplayName("EX-4 模板不可用：fail(FAILED,\"券模板不可用\")，不 ensure/不读 Excel/不 clear")
    void executeFailsWhenTemplateUnusable(CouponTemplate template) {
        CouponTask task = pendingTask(1, 1, 0);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(taskMapper.markRunning(TASK_ID)).thenReturn(1);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).fail(TASK_ID, CouponTask.FAILED, "券模板不可用");
        verifyNoInteractions(stockService, excelService);
    }

    // ---------------------------------------------------------------- EX-5..9

    @Test
    @DisplayName("EX-5 空名单 + 库存 clamp：ensure(0)、finish(SUCCESS,0,0,0)、clear")
    void executeEmptyListStartsStockAtZero() {
        CouponTask task = pendingTask(0, 1, 0);
        CouponTemplate template = usableTemplate(0, 5);
        stubEntry(task, template);
        stubRows();

        service.execute(TASK_ID);

        verify(stockService, times(1)).ensure(TEMPLATE_ID, 0);
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 0, 0, 0);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
    }

    @Test
    @DisplayName("EX-5b 库存初始化 = totalCount - templateIssuedBefore：100 - 20 = 80")
    void executeEnsuresRemainingStockExcludingIssuedBefore() {
        CouponTask task = pendingTask(100, 1, 0);
        task.setTemplateIssuedBefore(20);
        CouponTemplate template = usableTemplate(100, 20);
        stubEntry(task, template);
        stubRows();

        service.execute(TASK_ID);

        verify(stockService, times(1)).ensure(TEMPLATE_ID, 80);
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 0, 0);
    }

    @Test
    @DisplayName("EX-6 单行正常发券：UserCoupon 字段完整、通知一次、finish(SUCCESS,1,0,1)")
    void executeIssuesSingleCoupon() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        template.setValidDays(0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        stubRows(row(1, USER_ID));

        LocalDateTime before = LocalDateTime.now();
        service.execute(TASK_ID);
        LocalDateTime after = LocalDateTime.now();

        ArgumentCaptor<UserCoupon> couponCaptor = ArgumentCaptor.forClass(UserCoupon.class);
        verify(userCouponMapper, times(1)).insert(couponCaptor.capture());
        UserCoupon coupon = couponCaptor.getValue();
        assertNotNull(coupon.getId());
        assertEquals(USER_ID, coupon.getUserId());
        assertEquals(TEMPLATE_ID, coupon.getTemplateId());
        assertEquals(MERCHANT_ID, coupon.getMerchantId());
        assertEquals(new BigDecimal("100.00"), coupon.getThresholdAmount());
        assertEquals(new BigDecimal("20.00"), coupon.getDiscountAmount());
        assertEquals(Integer.valueOf(UserCoupon.UNUSED), coupon.getStatus());
        assertEquals(TASK_ID, coupon.getTaskId());
        assertEquals(ROOT_ID, coupon.getRootTaskId());
        assertNull(coupon.getBatchNo());
        assertNull(coupon.getCreatedAt());
        assertNull(coupon.getUsedAt());
        assertNotNull(coupon.getExpireAt());
        assertFalse(coupon.getExpireAt().isBefore(before.plusDays(1)));
        assertFalse(coupon.getExpireAt().isAfter(after.plusDays(1)));
        verify(couponNotifications, times(1)).pushReceived(
                USER_ID, coupon.getId(), TEMPLATE_ID, "定向券");
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 1);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
    }

    @Test
    @DisplayName("EX-7 断点之前的行跳过：不查用户/库存，lastRow 保持 4，finish(FAILED,0,0,4)")
    void executeSkipsRowsBeforeStartRow() {
        CouponTask task = pendingTask(1, 5, 4);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubRows(row(3, USER_ID));

        service.execute(TASK_ID);

        verifyNoInteractions(userMapper);
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(stockService, never()).deduct(any(), anyInt());
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 0, 4);
    }

    @Test
    @DisplayName("EX-7b 断点前的 userId 补进本轮去重：断点后同一用户跳过，不查用户/库存不大发券")
    void executeSkipsUserSeenBeforeStartRow() {
        CouponTask task = pendingTask(1, 5, 4);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubRows(row(3, USER_ID), row(6, USER_ID));

        service.execute(TASK_ID);

        verifyNoInteractions(userMapper);
        verify(userCouponMapper, never()).selectCount(any());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(stockService, never()).deduct(any(), anyInt());
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 0, 6);
    }

    @Test
    @DisplayName("EX-8 同一轮重复 userId：只写一次券，lastRow=2，finish(SUCCESS,1,0,2)")
    void executeDeduplicatesUserIdWithinRun() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        stubRows(row(1, USER_ID), row(2, USER_ID));

        service.execute(TASK_ID);

        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 2);
    }

    @Test
    @DisplayName("EX-9 root+user 已发过：success++，不查用户/限领/库存/不写券")
    void executeCountsRootIdempotentHitAsSuccess() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        when(userCouponMapper.countByRootUser(ROOT_ID, USER_ID)).thenReturn(1);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verifyNoInteractions(userMapper);
        verify(userCouponMapper, never()).selectCount(any());
        verify(stockService, never()).deduct(any(), anyInt());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 1);
    }

    // --------------------------------------------------------------- EX-10..17

    @ParameterizedTest(name = "user={0}")
    @MethodSource("unavailableUsers")
    @DisplayName("EX-10 用户不可用（null/status=1）：failed++，不扣库存不写券")
    void executeCountsUnavailableUserAsFailed(User user) {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        when(userCouponMapper.countByRootUser(ROOT_ID, USER_ID)).thenReturn(0);
        when(userMapper.selectById(USER_ID)).thenReturn(user);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(stockService, never()).deduct(any(), anyInt());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 1, 1);
    }

    @Test
    @DisplayName("EX-11 达到每人限领：failed++，wrapper 精确按 user_id/template_id 过滤")
    void executeCountsReachedLimitAsFailed() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        template.setPerUserLimit(2);
        stubEntry(task, template);
        when(userCouponMapper.countByRootUser(ROOT_ID, USER_ID)).thenReturn(0);
        when(userMapper.selectById(USER_ID)).thenReturn(user(0));
        when(userCouponMapper.selectCount(any())).thenReturn(2L);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        ArgumentCaptor<Wrapper<UserCoupon>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userCouponMapper, times(1)).selectCount(wrapperCaptor.capture());
        AbstractWrapper<UserCoupon, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("user_id"));
        assertTrue(where.contains("template_id"));
        assertTrue(params.containsValue(USER_ID));
        assertTrue(params.containsValue(TEMPLATE_ID));
        verify(stockService, never()).deduct(any(), anyInt());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 1, 1);
    }

    @Test
    @DisplayName("EX-12 缓存库存为 0：failed++，不扣 DB、不写券")
    void executeCountsSoldOutCacheAsFailed() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubRowBeforeStock(USER_ID);
        when(stockService.deduct(TEMPLATE_ID, 1)).thenReturn(0L);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(templateMapper, never()).deductIssuedCountForTask(TEMPLATE_ID);
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 1, 1);
    }

    @Test
    @DisplayName("EX-13 Redis 不可用但 DB 可扣：success++，不调用 restore")
    void executeFallsBackToDbWhenCacheUnavailable() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        when(stockService.deduct(TEMPLATE_ID, 1)).thenReturn(-1L);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(stockService, never()).restore(any(), anyInt());
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 1);
    }

    @Test
    @DisplayName("EX-14 缓存扣了但 DB 扣不到：restore(1)，failed++，不写券")
    void executeRestoresCacheWhenDbDeductMisses() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubRowBeforeStock(USER_ID);
        when(stockService.deduct(TEMPLATE_ID, 1)).thenReturn(1L);
        when(templateMapper.deductIssuedCountForTask(TEMPLATE_ID)).thenReturn(0);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(stockService, times(1)).restore(TEMPLATE_ID, 1);
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 1, 1);
    }

    @Test
    @DisplayName("EX-15 写券成功但通知抛异常：券仍算成功，不回补库存（新契约）")
    void executeCountsCouponSuccessWhenNotificationFails() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        doThrow(new RuntimeException("push down")).when(couponNotifications)
                .pushReceived(any(), any(), any(), any());
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
        verify(couponNotifications, times(1)).pushReceived(any(), any(), any(), any());
        verify(templateMapper, never()).releaseIssuedCount(any(), anyInt());
        verify(stockService, never()).restore(any(), anyInt());
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 1);
    }

    @Test
    @DisplayName("EX-16 唯一键竞争：回补 issued/库存，success++，不发通知")
    void executeTreatsDuplicateKeyAsSuccess() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        when(userCouponMapper.insert(any(UserCoupon.class))).thenThrow(new DuplicateKeyException("uk_root_user"));
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(templateMapper, times(1)).releaseIssuedCount(TEMPLATE_ID, 1);
        verify(stockService, times(1)).restore(TEMPLATE_ID, 1);
        verify(couponNotifications, never()).pushReceived(any(), any(), any(), any());
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 1);
    }

    @Test
    @DisplayName("EX-17 insert 其它异常：回补 issued/库存，failed++，不发通知")
    void executeCountsInsertFailureAsFailed() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        when(userCouponMapper.insert(any(UserCoupon.class))).thenThrow(new RuntimeException("db down"));
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(templateMapper, times(1)).releaseIssuedCount(TEMPLATE_ID, 1);
        verify(stockService, times(1)).restore(TEMPLATE_ID, 1);
        verify(couponNotifications, never()).pushReceived(any(), any(), any(), any());
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 1, 1);
    }

    // --------------------------------------------------------------- EX-18..23

    @Test
    @DisplayName("EX-18 第 100 行检测到取消：finish(CANCELLED,0,0,100) + clear，不发券")
    void executeStopsOnCancellationSample() {
        CouponTask task = pendingTask(100, 1, 0);
        CouponTemplate template = usableTemplate(100, 0);
        CouponTask cancelled = pendingTask(100, 1, 0);
        cancelled.setStatus(CouponTask.CANCELLED);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task, cancelled);
        when(taskMapper.markRunning(TASK_ID)).thenReturn(1);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(taskService.pathOf(task)).thenReturn(EXCEL_PATH);
        stubRows(row(100, USER_ID));

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.CANCELLED, 0, 0, 100);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(stockService, never()).deduct(any(), anyInt());
    }

    @Test
    @DisplayName("EX-18b 第 100 行采样时任务行已被删除：同样按取消处理")
    void executeStopsWhenCancellationSampleReturnsNull() {
        CouponTask task = pendingTask(100, 1, 0);
        CouponTemplate template = usableTemplate(100, 0);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task).thenReturn(null);
        when(taskMapper.markRunning(TASK_ID)).thenReturn(1);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(taskService.pathOf(task)).thenReturn(EXCEL_PATH);
        stubRows(row(100, USER_ID));

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.CANCELLED, 0, 0, 100);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
    }

    @Test
    @DisplayName("EX-19 非 100 倍数的行不检测取消：只查一次任务，正常发券 finish(SUCCESS,1,0,50)")
    void executeDoesNotSampleCancellationOnNonHundredRow() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        stubRows(row(50, USER_ID));

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).selectById(TASK_ID);
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 1, 0, 50);
    }

    @Test
    @DisplayName("EX-20 Excel 读取抛异常：fail(FAILED,\"boom\") + clear，不 finish")
    void executeFailsWhenExcelReadThrows() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        doThrow(new RuntimeException("boom")).when(excelService).read(any(), any());

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).fail(TASK_ID, CouponTask.FAILED, "boom");
        verify(stockService, times(1)).clear(TEMPLATE_ID);
        verify(taskMapper, never()).finish(any(), anyInt(), anyInt(), anyInt(), anyInt());
    }

    @ParameterizedTest(name = "message={0}")
    @MethodSource("readFailureMessages")
    @DisplayName("EX-21 异常消息为空/超长：分别落「执行异常」/前 240 字符")
    void executeTruncatesReadFailureMessage(String message, String expected) {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        doThrow(new RuntimeException(message)).when(excelService).read(any(), any());

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).fail(TASK_ID, CouponTask.FAILED, expected);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
    }

    @Test
    @DisplayName("EX-22 部分成功：finish(PARTIAL_SUCCESS,1,1,lastRow) + clear")
    void executeFinishesPartialSuccess() {
        CouponTask task = pendingTask(2, 1, 0);
        CouponTemplate template = usableTemplate(2, 0);
        stubEntry(task, template);
        stubHappyRow(USER_ID);
        when(userMapper.selectById(USER_ID + 1)).thenReturn(null);
        stubRows(row(1, USER_ID), row(2, USER_ID + 1));

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.PARTIAL_SUCCESS, 1, 1, 2);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
    }

    @Test
    @DisplayName("EX-23 全部失败：finish(FAILED,0,1,lastRow) + clear")
    void executeFinishesFailedWhenNothingSucceeds() {
        CouponTask task = pendingTask(1, 1, 0);
        CouponTemplate template = usableTemplate(1, 0);
        stubEntry(task, template);
        when(userCouponMapper.countByRootUser(ROOT_ID, USER_ID)).thenReturn(0);
        when(userMapper.selectById(USER_ID)).thenReturn(null);
        stubRows(row(1, USER_ID));

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.FAILED, 0, 1, 1);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
    }

    // ------------------------------------------------------------------- EX-24

    @Test
    @DisplayName("EX-24 每 100 条写进度：updateProgress(100,0,100) 一次，finish(SUCCESS,100,0,100)")
    void executeWritesProgressEveryHundredRows() {
        CouponTask task = pendingTask(100, 1, 0);
        CouponTemplate template = usableTemplate(100, 0);
        stubEntry(task, template);
        when(userCouponMapper.countByRootUser(eq(ROOT_ID), anyLong())).thenReturn(0);
        when(userMapper.selectById(any())).thenReturn(user(0));
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
        when(stockService.deduct(TEMPLATE_ID, 1)).thenReturn(1L);
        when(templateMapper.deductIssuedCountForTask(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.insert(any(UserCoupon.class))).thenReturn(1);
        CouponTaskExcelService.Row[] rows = new CouponTaskExcelService.Row[100];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = row(i + 1, USER_ID + i);
        }
        stubRows(rows);

        service.execute(TASK_ID);

        verify(taskMapper, times(1)).updateProgress(TASK_ID, 100, 0, 100);
        verify(taskMapper, times(1)).finish(TASK_ID, CouponTask.SUCCESS, 100, 0, 100);
        verify(stockService, times(1)).clear(TEMPLATE_ID);
    }

    // ---------------------------------------------------------------- helpers

    private void stubEntry(CouponTask task, CouponTemplate template) {
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(taskMapper.markRunning(TASK_ID)).thenReturn(1);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(taskService.pathOf(task)).thenReturn(EXCEL_PATH);
    }

    private void stubHappyRow(long userId) {
        when(userCouponMapper.countByRootUser(ROOT_ID, userId)).thenReturn(0);
        when(userMapper.selectById(userId)).thenReturn(user(0));
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
        when(stockService.deduct(TEMPLATE_ID, 1)).thenReturn(1L);
        when(templateMapper.deductIssuedCountForTask(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.insert(any(UserCoupon.class))).thenReturn(1);
    }

    private void stubRowBeforeStock(long userId) {
        when(userCouponMapper.countByRootUser(ROOT_ID, userId)).thenReturn(0);
        when(userMapper.selectById(userId)).thenReturn(user(0));
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
    }

    private void stubRows(CouponTaskExcelService.Row... rows) {
        doAnswer(invocation -> {
            CouponTaskExcelService.RowConsumer consumer = invocation.getArgument(1);
            for (CouponTaskExcelService.Row row : rows) {
                consumer.accept(row);
            }
            return null;
        }).when(excelService).read(any(), any());
    }

    private static AbstractWrapper<UserCoupon, ?, ?> detailOf(Wrapper<UserCoupon> wrapper) {
        return (AbstractWrapper<UserCoupon, ?, ?>) wrapper;
    }

    private static CouponTask pendingTask(int totalCount, int startRow, int readRow) {
        CouponTask task = new CouponTask();
        task.setId(TASK_ID);
        task.setTaskNo("CT100");
        task.setRootTaskId(ROOT_ID);
        task.setMerchantId(MERCHANT_ID);
        task.setTemplateId(TEMPLATE_ID);
        task.setStatus(CouponTask.PENDING);
        task.setTotalCount(totalCount);
        task.setStartRow(startRow);
        task.setReadRow(readRow);
        return task;
    }

    private static CouponTemplate usableTemplate(int totalCount, int issuedCount) {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setMerchantId(MERCHANT_ID);
        template.setTitle("定向券");
        template.setThresholdAmount(new BigDecimal("100.00"));
        template.setDiscountAmount(new BigDecimal("20.00"));
        template.setTotalCount(totalCount);
        template.setIssuedCount(issuedCount);
        template.setPerUserLimit(2);
        template.setValidDays(30);
        template.setStatus(1);
        template.setSaleMode(3);
        return template;
    }

    private static CouponTaskExcelService.Row row(int rowNo, long userId) {
        return new CouponTaskExcelService.Row(rowNo, userId);
    }

    private static User user(Integer status) {
        User user = new User();
        user.setId(USER_ID);
        user.setStatus(status);
        return user;
    }

    private static Stream<Arguments> unusableTemplates() {
        CouponTemplate offShelf = usableTemplate(10, 0);
        offShelf.setStatus(0);
        CouponTemplate notTargeted = usableTemplate(10, 0);
        notTargeted.setSaleMode(2);
        return Stream.of(
                Arguments.of((CouponTemplate) null),
                Arguments.of(offShelf),
                Arguments.of(notTargeted));
    }

    private static Stream<Arguments> unavailableUsers() {
        return Stream.of(
                Arguments.of((User) null),
                Arguments.of(user(1)));
    }

    private static Stream<Arguments> readFailureMessages() {
        return Stream.of(
                Arguments.of((String) null, "执行异常"),
                Arguments.of("", "执行异常"),
                Arguments.of("   ", "执行异常"),
                Arguments.of("x".repeat(300), "x".repeat(240)));
    }
}
