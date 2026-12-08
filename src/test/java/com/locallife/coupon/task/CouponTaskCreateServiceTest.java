package com.locallife.coupon.task;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 定向发券任务创建服务的单元测试：开关 → 目标券归属/可发放 → 执行中挡板 → 文件三道校验 → 落盘 →
 * 组装 PARSING 行 → 异步解析排队，以及各失败分支的文件清理与失败态回写。
 * <p>
 * 按规格 28 条矩阵锁定：异常码与文案原文、校验顺序、任务行初始快照（status=7、计数全 0、CT 编号、根任务）、
 * 真实落盘内容、失败时「删文件 / 保留任务行」的边界。不启 Spring、不连 DB/MQ，文件系统用 {@link TempDir}。
 */
class CouponTaskCreateServiceTest {

    private static final long MERCHANT_ID = 5L;
    private static final long STAFF_ID = 9L;
    private static final long TEMPLATE_ID = 7L;
    private static final String TEMPLATE_TITLE = "满100减10";
    private static final String XLSX_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private CouponTaskMapper taskMapper;
    private CouponTaskParseService parseService;
    private CouponTaskProperties properties;
    private CouponTaskService taskService;
    private CouponTaskCreateService service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        parseService = mock(CouponTaskParseService.class);
        properties = new CouponTaskProperties();
        taskService = mock(CouponTaskService.class);
        service = new CouponTaskCreateService(taskMapper, parseService, properties, taskService);
        when(taskService.storageDir()).thenReturn(tempDir);
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(targetTemplate());
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(0);
        when(taskMapper.insert(any(CouponTask.class))).thenReturn(1);
        when(parseService.submit(anyLong())).thenReturn(true);
    }

    // -------------------------------------------------------------- 正常路径

    @Test
    @DisplayName("N-1 正常创建：自定义标题 trim、未来预约保留、insert 与 submit 各 1 次")
    void createPersistsCustomTitleWithSchedule() throws IOException {
        LocalDateTime scheduledAt = LocalDateTime.now().plusHours(1);

        CouponTask task = service.create(command(" 双十一定向 ", scheduledAt, excelFile("users.xlsx", "userId\n1001\n")));

        assertEquals("双十一定向", task.getTitle());
        assertEquals(Long.valueOf(MERCHANT_ID), task.getMerchantId());
        assertEquals(Long.valueOf(TEMPLATE_ID), task.getTemplateId());
        assertEquals(Long.valueOf(STAFF_ID), task.getCreatedBy());
        assertEquals(scheduledAt, task.getScheduledAt());
        ArgumentCaptor<CouponTask> insertCaptor = ArgumentCaptor.forClass(CouponTask.class);
        verify(taskMapper, times(1)).insert(insertCaptor.capture());
        assertSame(insertCaptor.getValue(), task);
        verify(parseService, times(1)).submit(task.getId());
        verify(taskMapper, never()).failParsing(anyLong(), any());
        assertEquals(1L, storedFileCount());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("N-2 标题缺省：用模板标题拼默认名「满100减10 定向发券」")
    void createUsesDefaultTitleWhenBlank(String title) {
        CouponTask task = service.create(command(title, null, excelFile("users.xlsx", "userId\n1001\n")));

        assertEquals(TEMPLATE_TITLE + " 定向发券", task.getTitle());
        verify(taskMapper, times(1)).insert(any(CouponTask.class));
        verify(parseService, times(1)).submit(task.getId());
    }

    @Test
    @DisplayName("N-3 默认字段全套：雪花 id/CT 编号/根任务/EXCEL/计数全 0/PARSING/模板已发量")
    void createFillsDefaultSnapshot() {
        CouponTask task = service.create(command(" 双十一定向 ", LocalDateTime.now().plusHours(1),
                excelFile("users.xlsx", "userId\n1001\n")));

        assertTrue(task.getId() > 0);
        assertEquals("CT" + task.getId(), task.getTaskNo());
        assertEquals(task.getId(), task.getRootTaskId());
        assertNull(task.getParentTaskId());
        assertEquals("EXCEL", task.getSourceType());
        assertEquals(task.getId() + ".xlsx", task.getSourceFile());
        assertEquals(Integer.valueOf(1), task.getStartRow());
        assertEquals(Integer.valueOf(CouponTask.PARSING), task.getStatus());
        assertEquals(Integer.valueOf(7), task.getStatus());
        assertEquals(Integer.valueOf(0), task.getSourceTotalRows());
        assertEquals(Integer.valueOf(0), task.getTotalCount());
        assertEquals(Integer.valueOf(0), task.getSuccessCount());
        assertEquals(Integer.valueOf(0), task.getFailedCount());
        assertEquals(Integer.valueOf(0), task.getDuplicateRows());
        assertEquals(Integer.valueOf(0), task.getInvalidRows());
        assertEquals(Integer.valueOf(0), task.getReadRow());
        assertEquals(Integer.valueOf(42), task.getTemplateIssuedBefore());
        assertNull(task.getRetryMode());
        assertNull(task.getResumeFromRow());
        assertNull(task.getResumeFromBatch());
        assertNull(task.getErrorMessage());
        assertNull(task.getStartedAt());
        assertNull(task.getFinishedAt());
    }

    @ParameterizedTest(name = "issuedCount={0}")
    @MethodSource("issuedCountCases")
    @DisplayName("N-4 templateIssuedBefore：模板 issuedCount 为 null 时落 0，否则原值")
    void createSnapshotsIssuedCount(Integer issuedCount, int expected) {
        CouponTemplate tpl = targetTemplate();
        tpl.setIssuedCount(issuedCount);
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(tpl);

        CouponTask task = service.create(command(null, null, excelFile("users.xlsx", "userId\n1001\n")));

        assertEquals(Integer.valueOf(expected), task.getTemplateIssuedBefore());
    }

    @ParameterizedTest(name = "scheduledAt={0}")
    @MethodSource("scheduleCases")
    @DisplayName("N-5 预约时间：严格晚于当前才保留，过去/相等归 null＝立即执行")
    void createNormalizesSchedule(LocalDateTime scheduledAt, boolean keep) {
        CouponTask task = service.create(command("定向", scheduledAt, excelFile("users.xlsx", "userId\n1001\n")));

        if (keep) {
            assertEquals(scheduledAt, task.getScheduledAt());
        } else {
            assertNull(task.getScheduledAt());
        }
    }

    @Test
    @DisplayName("N-6 文件真实落盘：tempDir/<id>.xlsx 内容与上传一致")
    void createWritesUploadedFileToStorageDir() throws IOException {
        byte[] content = "userId\n1001\n1002\n".getBytes(StandardCharsets.UTF_8);

        CouponTask task = service.create(command("定向", null,
                new MockMultipartFile("file", "users.xlsx", XLSX_TYPE, content)));

        Path saved = tempDir.resolve(task.getId() + ".xlsx");
        assertTrue(Files.exists(saved), () -> "文件应落在 storageDir：" + saved);
        assertArrayEquals(content, Files.readAllBytes(saved));
        assertEquals(task.getId() + ".xlsx", task.getSourceFile());
    }

    @Test
    @DisplayName("N-7 调用顺序：校验模板 → 执行中挡板 → insert → submit，返回 insert 的同一引用")
    void createRunsChecksInOrder() {
        CouponTask task = service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n")));

        ArgumentCaptor<CouponTask> insertCaptor = ArgumentCaptor.forClass(CouponTask.class);
        verify(taskMapper, times(1)).insert(insertCaptor.capture());
        assertSame(insertCaptor.getValue(), task);

        InOrder order = inOrder(taskService, taskMapper, parseService);
        order.verify(taskService).requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID);
        order.verify(taskMapper).countActiveByTemplate(TEMPLATE_ID);
        order.verify(taskMapper).insert(any(CouponTask.class));
        order.verify(parseService).submit(task.getId());
    }

    @Test
    @DisplayName("N-8 文件大小正好等于上限：放行（阈值用严格大于）")
    void createAcceptsFileAtSizeLimit() {
        assertEquals(10L * 1024 * 1024, properties.getFileMaxBytes(), "默认上限应为 10 MB");
        MultipartFile file = mockFile(properties.getFileMaxBytes(), "users.xlsx");

        CouponTask task = service.create(command("定向", null, file));

        assertEquals(Integer.valueOf(CouponTask.PARSING), task.getStatus());
        verify(taskMapper, times(1)).insert(any(CouponTask.class));
        verify(parseService, times(1)).submit(task.getId());
    }

    // -------------------------------------------------------- 入参/前置校验

    @Test
    @DisplayName("V-1 功能开关关闭：BIZ_ERROR「定向发券暂未开放」，不查库不碰文件")
    void createRejectsWhenDisabled() {
        properties.setEnabled(false);

        assertBizError(ResultCode.BIZ_ERROR, "定向发券暂未开放",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        verifyNoInteractions(taskService, taskMapper, parseService);
    }

    @Test
    @DisplayName("V-2 模板不存在/不属于本店：404「优惠券不存在」，本类不吞异常")
    void createPropagatesTemplateNotFound() {
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "优惠券不存在"));

        assertBizError(ResultCode.NOT_FOUND, "优惠券不存在",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        verify(taskMapper, never()).countActiveByTemplate(TEMPLATE_ID);
        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    @Test
    @DisplayName("V-3 模板不可发放：1000「该券当前不可发放」，后续零调用")
    void createPropagatesTemplateNotAvailable() {
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID))
                .thenThrow(new BizException(ResultCode.BIZ_ERROR, "该券当前不可发放"));

        assertBizError(ResultCode.BIZ_ERROR, "该券当前不可发放",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        verify(taskMapper, never()).countActiveByTemplate(TEMPLATE_ID);
        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    @Test
    @DisplayName("V-4 模板不是定向券：1000「只有定向券可以创建发券任务」，后续零调用")
    void createPropagatesTemplateNotDirected() {
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID))
                .thenThrow(new BizException(ResultCode.BIZ_ERROR, "只有定向券可以创建发券任务"));

        assertBizError(ResultCode.BIZ_ERROR, "只有定向券可以创建发券任务",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        verify(taskMapper, never()).countActiveByTemplate(TEMPLATE_ID);
        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    @Test
    @DisplayName("V-5 同模板有执行中任务：BIZ_ERROR「该券有执行中的任务，请等待完成」，且未校验文件")
    void createRejectsActiveTask() {
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(1);

        assertBizError(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成",
                () -> service.create(command("定向", null, null)));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("blankFiles")
    @DisplayName("V-6 文件缺失/为空：PARAM_ERROR「请上传 Excel 文件」，不 insert 不落盘")
    void createRejectsMissingFile(MultipartFile file) {
        assertBizError(ResultCode.PARAM_ERROR, "请上传 Excel 文件",
                () -> service.create(command("定向", null, file)));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
        verify(taskService, never()).storageDir();
    }

    @Test
    @DisplayName("V-7 文件超限：PARAM_ERROR「文件不能超过 10 MB」，不落盘不 insert")
    void createRejectsOversizedFile() throws IOException {
        MultipartFile file = mockFile(properties.getFileMaxBytes() + 1, "users.xlsx");

        assertBizError(ResultCode.PARAM_ERROR, "文件不能超过 10 MB",
                () -> service.create(command("定向", null, file)));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(taskService, never()).storageDir();
        assertEquals(0L, storedFileCount());
    }

    @ParameterizedTest(name = "filename={0}")
    @MethodSource("invalidFileNames")
    @DisplayName("V-8 扩展名非法：PARAM_ERROR「请上传包含 userId 列的 .xlsx 文件」，不落盘")
    void createRejectsNonXlsxName(String filename) {
        MultipartFile file = mockFile(100, filename);

        assertBizError(ResultCode.PARAM_ERROR, "请上传包含 userId 列的 .xlsx 文件",
                () -> service.create(command("定向", null, file)));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(taskService, never()).storageDir();
    }

    @Test
    @DisplayName("V-9 扩展名大小写：USERS.XLSX 放行并正常创建")
    void createAcceptsUpperCaseExtension() {
        CouponTask task = service.create(command("定向", null, excelFile("USERS.XLSX", "userId\n1001\n")));

        assertEquals(Integer.valueOf(CouponTask.PARSING), task.getStatus());
        assertEquals(task.getId() + ".xlsx", task.getSourceFile());
        verify(taskMapper, times(1)).insert(any(CouponTask.class));
        verify(parseService, times(1)).submit(task.getId());
    }

    @Test
    @DisplayName("V-10 校验顺序锁定：执行中挡板先于文件校验，file=null 也先报挡板")
    void createChecksActiveTaskBeforeFileValidation() {
        when(taskMapper.countActiveByTemplate(TEMPLATE_ID)).thenReturn(2);

        assertBizError(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成",
                () -> service.create(command("定向", null, null)));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    // ------------------------------------------------------------ 失败与清理

    @Test
    @DisplayName("F-1 落盘 IO 失败：SYSTEM_ERROR「文件保存失败」，不 insert 不 submit")
    void createWrapsTransferFailure() throws IOException {
        MultipartFile file = mockFile(100, "users.xlsx");
        doThrow(new IOException("disk")).when(file).transferTo(any(Path.class));

        assertBizError(ResultCode.SYSTEM_ERROR, "文件保存失败",
                () -> service.create(command("定向", null, file)));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
        assertEquals(0L, storedFileCount());
    }

    @Test
    @DisplayName("F-2 目录创建失败：storageDir 指向普通文件 → SYSTEM_ERROR「文件保存失败」")
    void createWrapsDirectoryCreationFailure() throws IOException {
        Path storageAsFile = tempDir.resolve("not-a-dir");
        Files.createFile(storageAsFile);
        when(taskService.storageDir()).thenReturn(storageAsFile);

        assertBizError(ResultCode.SYSTEM_ERROR, "文件保存失败",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    @Test
    @DisplayName("F-3 落库失败：原样抛同一异常实例，刚写的文件被删除")
    void createPropagatesInsertFailureAndDeletesFile() throws IOException {
        IllegalStateException failure = new IllegalStateException("db down");
        when(taskMapper.insert(any(CouponTask.class))).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        assertSame(failure, thrown);
        assertEquals(0L, storedFileCount(), "insert 失败后必须清理已落盘文件");
        verify(taskMapper, never()).failParsing(anyLong(), any());
        verify(parseService, never()).submit(any());
    }

    @Test
    @DisplayName("F-4 解析队列已满：回写失败态 + 删文件 + SYSTEM_ERROR「系统繁忙，请稍后重试」")
    void createFailsWhenParseQueueFull() throws IOException {
        when(parseService.submit(anyLong())).thenReturn(false);

        assertBizError(ResultCode.SYSTEM_ERROR, "系统繁忙，请稍后重试",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        CouponTask inserted = captureInsertedTask();
        verify(taskMapper, times(1)).failParsing(inserted.getId(), "解析任务繁忙，请稍后重试");
        assertEquals(0L, storedFileCount(), "排队失败后必须清理已落盘文件");
    }

    @Test
    @DisplayName("F-5 提交解析抛异常：按失败处理，回写失败态 + 删文件 + 系统繁忙")
    void createTreatsSubmitExceptionAsFailure() throws IOException {
        when(parseService.submit(anyLong())).thenThrow(new RuntimeException("mq"));

        assertBizError(ResultCode.SYSTEM_ERROR, "系统繁忙，请稍后重试",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        CouponTask inserted = captureInsertedTask();
        verify(taskMapper, times(1)).failParsing(inserted.getId(), "解析任务繁忙，请稍后重试");
        assertEquals(0L, storedFileCount(), "排队失败后必须清理已落盘文件");
    }

    @Test
    @DisplayName("F-6 回写失败态自身抛异常：抛该异常而非「系统繁忙」，文件未删除（P1）")
    void createPropagatesFailParsingFailure() throws IOException {
        when(parseService.submit(anyLong())).thenReturn(false);
        IllegalStateException failure = new IllegalStateException("db down");
        when(taskMapper.failParsing(anyLong(), any())).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        assertSame(failure, thrown);
        CouponTask inserted = captureInsertedTask();
        assertTrue(Files.exists(tempDir.resolve(inserted.getId() + ".xlsx")),
                "failParsing 抛异常时文件未被清理（P1 边界）");
        assertEquals(1L, storedFileCount());
    }

    @Test
    @DisplayName("F-7 失败路径无事务回滚：insert 1 次 + failParsing 1 次，无删除任务行")
    void createLeavesTaskRowOnSubmitFailure() {
        when(parseService.submit(anyLong())).thenReturn(false);

        assertBizError(ResultCode.SYSTEM_ERROR, "系统繁忙，请稍后重试",
                () -> service.create(command("定向", null, excelFile("users.xlsx", "userId\n1001\n"))));

        CouponTask inserted = captureInsertedTask();
        verify(taskMapper, times(1)).countActiveByTemplate(TEMPLATE_ID);
        verify(taskMapper, times(1)).failParsing(inserted.getId(), "解析任务繁忙，请稍后重试");
        verifyNoMoreInteractions(taskMapper);
    }

    // ---------------------------------------------------------------- 边界

    @Test
    @DisplayName("B-1 默认标题自身超长：文件已落盘后被删，PARAM_ERROR「任务名称过长」")
    void createRejectsOverlongDefaultTitle() throws IOException {
        CouponTemplate tpl = targetTemplate();
        tpl.setTitle("t".repeat(64));
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(tpl);

        assertBizError(ResultCode.PARAM_ERROR, "任务名称过长",
                () -> service.create(command(null, null, excelFile("users.xlsx", "userId\n1001\n"))));

        assertEquals(0L, storedFileCount(), "报错前写入的文件必须被清理");
        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(parseService, never()).submit(any());
    }

    @Test
    @DisplayName("B-2 模板标题为 null：默认标题为字面量「null 定向发券」")
    void createBuildsDefaultTitleFromNullTemplateTitle() {
        CouponTemplate tpl = targetTemplate();
        tpl.setTitle(null);
        when(taskService.requireOwnedTargetTemplate(MERCHANT_ID, TEMPLATE_ID)).thenReturn(tpl);

        CouponTask task = service.create(command(null, null, excelFile("users.xlsx", "userId\n1001\n")));

        assertEquals("null 定向发券", task.getTitle());
        assertEquals(9, task.getTitle().length());
        verify(taskMapper, times(1)).insert(any(CouponTask.class));
        verify(parseService, times(1)).submit(task.getId());
    }

    @Test
    @DisplayName("B-3 文件名仅扩展名「.xlsx」：endsWith 判定放行")
    void createAcceptsExtensionOnlyFileName() {
        CouponTask task = service.create(command("定向", null, excelFile(".xlsx", "userId\n1001\n")));

        assertEquals(Integer.valueOf(CouponTask.PARSING), task.getStatus());
        verify(taskMapper, times(1)).insert(any(CouponTask.class));
        verify(parseService, times(1)).submit(task.getId());
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private CouponTask captureInsertedTask() {
        ArgumentCaptor<CouponTask> insertCaptor = ArgumentCaptor.forClass(CouponTask.class);
        verify(taskMapper, times(1)).insert(insertCaptor.capture());
        return insertCaptor.getValue();
    }

    private long storedFileCount() throws IOException {
        try (Stream<Path> files = Files.list(tempDir)) {
            return files.count();
        }
    }

    private static CouponTaskCreateService.CreateCommand command(String title, LocalDateTime scheduledAt,
                                                                 MultipartFile file) {
        return new CouponTaskCreateService.CreateCommand(MERCHANT_ID, STAFF_ID, TEMPLATE_ID, title, scheduledAt, file);
    }

    private static MockMultipartFile excelFile(String filename, String content) {
        return new MockMultipartFile("file", filename, XLSX_TYPE, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * MultipartFile#isEmpty()/transferTo(Path) 都是接口 default 方法，mock 下必须显式 stub isEmpty()。
     */
    private static MultipartFile mockFile(long size, String filename) {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(size);
        when(file.getOriginalFilename()).thenReturn(filename);
        return file;
    }

    private static CouponTemplate targetTemplate() {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setMerchantId(MERCHANT_ID);
        template.setMerchantName("测试商家");
        template.setTitle(TEMPLATE_TITLE);
        template.setTotalCount(100);
        template.setIssuedCount(42);
        template.setStatus(1);
        template.setSaleMode(3);
        return template;
    }

    private static Stream<Arguments> issuedCountCases() {
        return Stream.of(
                Arguments.of((Integer) null, 0),
                Arguments.of(0, 0),
                Arguments.of(37, 37));
    }

    private static Stream<Arguments> scheduleCases() {
        LocalDateTime future = LocalDateTime.now().plusHours(1);
        return Stream.of(
                Arguments.of(future, true),
                Arguments.of(LocalDateTime.now().minusSeconds(1), false),
                Arguments.of(LocalDateTime.now(), false));
    }

    private static Stream<Arguments> blankFiles() {
        return Stream.of(
                Arguments.of((MultipartFile) null),
                Arguments.of(new MockMultipartFile("file", "users.xlsx", XLSX_TYPE, new byte[0])));
    }

    private static Stream<Arguments> invalidFileNames() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("users.xls"),
                Arguments.of("users.csv"),
                Arguments.of("users"),
                Arguments.of("users.xlsx.txt"));
    }
}
