package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.settlement.entity.SettlementExportTask;
import com.locallife.settlement.mapper.SettlementExportTaskMapper;
import com.locallife.settlement.support.SettlementExportDirectory;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 结算导出任务服务的单元测试：创建（只写 status=0 元数据）、详情、列表（超管看全部/其他人只看自己）、
 * 下载前置校验（必须完成 + 文件仍在导出目录）。
 * <p>
 * 本类此前逻辑覆盖为 0。矩阵重点锁：① 文案原文（403/400/404/1000 四套）；② create 只落 0 且无幂等；
 * ③ page 的 all 开关与 admin_id 过滤；④ download 的状态门禁与文件校验（isRegularFile 是静态方法，
 * 成功用例必须用真实临时文件）。
 */
class SettlementExportTaskServiceTest {

    private static final Long ADMIN_ID = 900L;
    private static final Long MERCHANT_ID = 5L;
    private static final String TASK_NO = "SE1750000000000000000";
    private static final String FILE_NAME = "结算账单-20261201000000-SE1750000000000000000.xlsx";
    private static final String FILE_PATH = "/tmp/locallife-settlement-exports/" + FILE_NAME;
    private static final LocalDate PERIOD_DATE = LocalDate.of(2026, 12, 1);
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime FINISHED_AT = LocalDateTime.of(2026, 12, 1, 0, 5);

    private SettlementExportTaskMapper taskMapper;
    private SettlementExportDirectory exportDirectory;
    private SettlementExportTaskService service;

    @TempDir
    Path tempDir;

    /**
     * view/download 的 requireTask 与 page 都会构造 Wrapper，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initSettlementExportTaskTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SettlementExportTask.class);
    }

    @BeforeEach
    void setUp() {
        taskMapper = mock(SettlementExportTaskMapper.class);
        exportDirectory = mock(SettlementExportDirectory.class);
        service = new SettlementExportTaskService(taskMapper, exportDirectory);
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("C-1 正常创建：只落 status=0 与过滤条件，taskNo 以 SE 开头，其余字段全 null")
    void createPersistsPendingTask() {
        when(taskMapper.insert(any(SettlementExportTask.class))).thenReturn(1);

        SettlementExportTaskService.CreateResult result = service.create(ADMIN_ID, MERCHANT_ID, 0, PERIOD_DATE);

        assertTrue(result.taskNo().startsWith("SE"), () -> "taskNo 应以 SE 开头：" + result.taskNo());
        assertTrue(result.taskNo().length() > 2);
        assertEquals(Integer.valueOf(SettlementExportTask.STATUS_PENDING), result.status());
        SettlementExportTask inserted = captureInserted();
        assertEquals(result.taskNo(), inserted.getTaskNo());
        assertEquals(ADMIN_ID, inserted.getAdminId());
        assertEquals(MERCHANT_ID, inserted.getMerchantId());
        assertEquals(Integer.valueOf(0), inserted.getStatusFilter());
        assertEquals(PERIOD_DATE, inserted.getPeriodDate());
        assertEquals(Integer.valueOf(SettlementExportTask.STATUS_PENDING), inserted.getStatus());
        assertNull(inserted.getFileName());
        assertNull(inserted.getFilePath());
        assertNull(inserted.getRowCount());
        assertNull(inserted.getErrorMessage());
        assertNull(inserted.getFinishedAt());
        verify(taskMapper, times(1)).insert(any(SettlementExportTask.class));
    }

    @Test
    @DisplayName("C-2 adminId 为 null：FORBIDDEN「需要管理员权限」，不 insert")
    void createRejectsMissingAdmin() {
        assertBizError(ResultCode.FORBIDDEN, "需要管理员权限", () -> service.create(null, MERCHANT_ID, 0, null));

        verifyNoInteractions(taskMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("validSettlementStatuses")
    @DisplayName("C-3 账单状态边界：0/1/null 都成功，statusFilter 原样落库")
    void createAcceptsValidSettlementStatus(Integer status) {
        when(taskMapper.insert(any(SettlementExportTask.class))).thenReturn(1);

        service.create(ADMIN_ID, MERCHANT_ID, status, PERIOD_DATE);

        assertEquals(status, captureInserted().getStatusFilter());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("C-4 账单状态非法：PARAM_ERROR「status 只支持 0（待打款）或 1（已打款）」，不 insert")
    void createRejectsInvalidSettlementStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "status 只支持 0（待打款）或 1（已打款）",
                () -> service.create(ADMIN_ID, MERCHANT_ID, status, PERIOD_DATE));

        verifyNoInteractions(taskMapper);
    }

    @Test
    @DisplayName("C-5 过滤条件原样落库：merchantId/periodDate 为 null 表示不过滤")
    void createKeepsNullFilters() {
        when(taskMapper.insert(any(SettlementExportTask.class))).thenReturn(1);

        service.create(ADMIN_ID, null, null, null);

        SettlementExportTask inserted = captureInserted();
        assertNull(inserted.getMerchantId());
        assertNull(inserted.getPeriodDate());
        assertNull(inserted.getStatusFilter());
        assertEquals(Integer.valueOf(SettlementExportTask.STATUS_PENDING), inserted.getStatus());
    }

    @Test
    @DisplayName("C-6 taskNo 唯一：连续两次创建得到两个不同的 SE 任务号")
    void createGeneratesDistinctTaskNumbers() {
        when(taskMapper.insert(any(SettlementExportTask.class))).thenReturn(1);

        SettlementExportTaskService.CreateResult first = service.create(ADMIN_ID, MERCHANT_ID, 0, PERIOD_DATE);
        SettlementExportTaskService.CreateResult second = service.create(ADMIN_ID, MERCHANT_ID, 0, PERIOD_DATE);

        assertFalse(first.taskNo().equals(second.taskNo()), "同一参数两次创建也应得到不同 taskNo");
        assertTrue(first.taskNo().startsWith("SE"));
        assertTrue(second.taskNo().startsWith("SE"));
        ArgumentCaptor<SettlementExportTask> insertCaptor = ArgumentCaptor.forClass(SettlementExportTask.class);
        verify(taskMapper, times(2)).insert(insertCaptor.capture());
        List<SettlementExportTask> inserted = insertCaptor.getAllValues();
        assertEquals(inserted.get(0).getTaskNo(), first.taskNo());
        assertEquals(inserted.get(1).getTaskNo(), second.taskNo());
    }

    @Test
    @DisplayName("C-7 无幂等（现状锁定）：重复创建不报「已有任务」，产生两条 status=0 任务")
    void createHasNoIdempotency() {
        when(taskMapper.insert(any(SettlementExportTask.class))).thenReturn(1);

        service.create(ADMIN_ID, MERCHANT_ID, 0, PERIOD_DATE);
        service.create(ADMIN_ID, MERCHANT_ID, 0, PERIOD_DATE);

        ArgumentCaptor<SettlementExportTask> insertCaptor = ArgumentCaptor.forClass(SettlementExportTask.class);
        verify(taskMapper, times(2)).insert(insertCaptor.capture());
        for (SettlementExportTask task : insertCaptor.getAllValues()) {
            assertEquals(Integer.valueOf(SettlementExportTask.STATUS_PENDING), task.getStatus());
        }
    }

    @Test
    @DisplayName("C-8 insert 异常传播：原样抛出（不转 BizException），insert 已 1 次")
    void createPropagatesInsertFailure() {
        IllegalStateException failure = new IllegalStateException("db");
        when(taskMapper.insert(any(SettlementExportTask.class))).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.create(ADMIN_ID, MERCHANT_ID, 0, PERIOD_DATE));

        assertSame(failure, thrown);
        verify(taskMapper, times(1)).insert(any(SettlementExportTask.class));
    }

    @Test
    @DisplayName("C-9 校验顺序：adminId 先于账单状态")
    void createValidatesAdminBeforeStatus() {
        assertBizError(ResultCode.FORBIDDEN, "需要管理员权限",
                () -> service.create(null, MERCHANT_ID, 9, PERIOD_DATE));
        assertBizError(ResultCode.PARAM_ERROR, "status 只支持 0（待打款）或 1（已打款）",
                () -> service.create(ADMIN_ID, MERCHANT_ID, 9, PERIOD_DATE));

        verifyNoInteractions(taskMapper);
    }

    // ------------------------------------------------------------------- view

    @Test
    @DisplayName("V-1 详情正常：10 字段 TaskView，不含 filePath/adminId")
    void viewReturnsTaskView() {
        when(taskMapper.selectOne(any())).thenReturn(task(SettlementExportTask.STATUS_DONE));

        SettlementExportTaskService.TaskView view = service.view(TASK_NO);

        assertEquals(new SettlementExportTaskService.TaskView(TASK_NO, MERCHANT_ID, 0, PERIOD_DATE,
                SettlementExportTask.STATUS_DONE, 120, null, FILE_NAME, CREATED_AT, FINISHED_AT), view);
        List<String> components = Arrays.stream(
                        SettlementExportTaskService.TaskView.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
        assertEquals(10, components.size());
        assertFalse(components.contains("filePath"), "服务端路径不外泄");
        assertFalse(components.contains("adminId"), "TaskView 不含创建人");
        verify(taskMapper, times(1)).selectOne(any());
    }

    @ParameterizedTest(name = "taskNo={0}")
    @MethodSource("blankTaskNos")
    @DisplayName("V-2 taskNo 空白：PARAM_ERROR「缺少任务号」，不查库")
    void viewRejectsBlankTaskNo(String taskNo) {
        assertBizError(ResultCode.PARAM_ERROR, "缺少任务号", () -> service.view(taskNo));

        verifyNoInteractions(taskMapper);
    }

    @Test
    @DisplayName("V-3 任务不存在：NOT_FOUND「导出任务不存在」")
    void viewRejectsMissingTask() {
        when(taskMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "导出任务不存在", () -> service.view(TASK_NO));
    }

    @Test
    @DisplayName("V-4 列表 all=true（超管）：不加 admin_id 条件，created_at/id 倒序")
    void pageForSuperAdminQueriesAll() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1,
                List.of(task(SettlementExportTask.STATUS_DONE))));

        PageResult<SettlementExportTaskService.TaskView> result = service.page(ADMIN_ID, true, pageQuery("1", "20"));

        assertEquals(1L, result.total());
        assertEquals(1, result.records().size());
        AbstractWrapper<SettlementExportTask, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(hasCondition(where, "admin_id"), () -> "超管不按 admin_id 过滤：" + where);
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "不应绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("V-5 列表 all=false（普通管理员）：wrapper 含 admin_id = ?(900)")
    void pageForNormalAdminFiltersByAdminId() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.page(ADMIN_ID, false, pageQuery("1", "20"));

        assertEquals(ADMIN_ID, conditionValue(capturePageWrapper(), "admin_id", "="));
    }

    @Test
    @DisplayName("V-6 列表 all=false 且 adminId 为 null：不抛异常，admin_id 绑 null，返回空页")
    void pageBindsNullAdminId() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<SettlementExportTaskService.TaskView> result = service.page(null, false, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<SettlementExportTask, ?, ?> wrapper = capturePageWrapper();
        assertTrue(hasCondition(wrapper.getSqlSegment(), "admin_id"),
                () -> "adminId 为空也必须拼条件：" + wrapper.getSqlSegment());
        assertNull(conditionValue(wrapper, "admin_id", "="));
    }

    @Test
    @DisplayName("V-7 空页与分页钳制：records=[]、hasMore=false、传出 Page 为 1/100")
    void pageReturnsEmptyPageWithClampedPaging() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        PageResult<SettlementExportTaskService.TaskView> result = service.page(ADMIN_ID, true,
                pageQuery("0", "1000"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(taskMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("V-8 query 为 null：NPE（query.toPage），不查库")
    void pageFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.page(ADMIN_ID, false, null));

        verify(taskMapper, never()).selectPage(any(), any());
    }

    // --------------------------------------------------------------- download

    @Test
    @DisplayName("D-1 下载成功（真实文件）：返回路径与任务文件名，不修改任务")
    void downloadReturnsReadyFile() throws Exception {
        Path file = Files.writeString(tempDir.resolve(FILE_NAME), "xlsx-content");
        SettlementExportTask task = task(SettlementExportTask.STATUS_DONE);
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(exportDirectory.storedFile(FILE_PATH)).thenReturn(file);

        SettlementExportTaskService.DownloadFile download = service.download(TASK_NO);

        assertSame(file, download.path());
        assertEquals(FILE_NAME, download.fileName());
        verify(taskMapper, never()).insert(any(SettlementExportTask.class));
        verify(taskMapper, never()).update(any(), any());
        verify(taskMapper, never()).delete(any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {SettlementExportTask.STATUS_PENDING, SettlementExportTask.STATUS_RUNNING,
            SettlementExportTask.STATUS_FAILED})
    @DisplayName("D-2 任务未完成（0/1/3/null）：BIZ_ERROR「任务尚未完成，暂不能下载」，不碰目录")
    void downloadRejectsUnfinishedTask(Integer status) {
        SettlementExportTask task = task(status);
        when(taskMapper.selectOne(any())).thenReturn(task);

        assertBizError(ResultCode.BIZ_ERROR, "任务尚未完成，暂不能下载", () -> service.download(TASK_NO));

        verifyNoInteractions(exportDirectory);
    }

    @Test
    @DisplayName("D-3 任务不存在：NOT_FOUND「导出任务不存在」，不碰目录")
    void downloadRejectsMissingTask() {
        when(taskMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "导出任务不存在", () -> service.download(TASK_NO));

        verifyNoInteractions(exportDirectory);
    }

    @Test
    @DisplayName("D-4 taskNo 空白：PARAM_ERROR「缺少任务号」，不查库")
    void downloadRejectsBlankTaskNo() {
        assertBizError(ResultCode.PARAM_ERROR, "缺少任务号", () -> service.download(null));

        verifyNoInteractions(taskMapper, exportDirectory);
    }

    @Test
    @DisplayName("D-5 filePath 为空：NOT_FOUND「导出文件不存在或已被清理，请重新创建导出任务」")
    void downloadRejectsEmptyFilePath() {
        SettlementExportTask task = task(SettlementExportTask.STATUS_DONE);
        task.setFilePath(null);
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(exportDirectory.storedFile(null)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "导出文件不存在或已被清理，请重新创建导出任务",
                () -> service.download(TASK_NO));
    }

    @Test
    @DisplayName("D-6 文件路径越界（脏数据）：目录前缀校验失败 → 同一 404")
    void downloadRejectsPathOutsideExportDir() {
        SettlementExportTask task = task(SettlementExportTask.STATUS_DONE);
        task.setFilePath("/etc/passwd");
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(exportDirectory.storedFile("/etc/passwd")).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "导出文件不存在或已被清理，请重新创建导出任务",
                () -> service.download(TASK_NO));
    }

    @Test
    @DisplayName("D-7 文件已被清理：isRegularFile=false → 同一 404")
    void downloadRejectsMissingFile() {
        SettlementExportTask task = task(SettlementExportTask.STATUS_DONE);
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(exportDirectory.storedFile(FILE_PATH)).thenReturn(tempDir.resolve("gone.xlsx"));

        assertBizError(ResultCode.NOT_FOUND, "导出文件不存在或已被清理，请重新创建导出任务",
                () -> service.download(TASK_NO));
    }

    @Test
    @DisplayName("D-8 fileName 为空回退：取文件系统文件名 abc.xlsx")
    void downloadFallsBackToFileSystemName() throws Exception {
        Path file = Files.writeString(tempDir.resolve("abc.xlsx"), "xlsx-content");
        SettlementExportTask task = task(SettlementExportTask.STATUS_DONE);
        task.setFileName(null);
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(exportDirectory.storedFile(FILE_PATH)).thenReturn(file);

        SettlementExportTaskService.DownloadFile download = service.download(TASK_NO);

        assertEquals("abc.xlsx", download.fileName());
        assertSame(file, download.path());
    }

    @Test
    @DisplayName("D-9 下载只读：只调用 selectOne 与 storedFile")
    void downloadIsReadOnly() throws Exception {
        Path file = Files.writeString(tempDir.resolve(FILE_NAME), "xlsx-content");
        when(taskMapper.selectOne(any())).thenReturn(task(SettlementExportTask.STATUS_DONE));
        when(exportDirectory.storedFile(FILE_PATH)).thenReturn(file);

        service.download(TASK_NO);

        verify(taskMapper, times(1)).selectOne(any());
        verifyNoMoreInteractions(taskMapper);
        verify(exportDirectory, times(1)).storedFile(FILE_PATH);
        verifyNoMoreInteractions(exportDirectory);
    }

    // ---------------------------------------------------------------- helpers

    private SettlementExportTask captureInserted() {
        ArgumentCaptor<SettlementExportTask> insertCaptor = ArgumentCaptor.forClass(SettlementExportTask.class);
        verify(taskMapper, times(1)).insert(insertCaptor.capture());
        return insertCaptor.getValue();
    }

    private AbstractWrapper<SettlementExportTask, ?, ?> capturePageWrapper() {
        ArgumentCaptor<Wrapper<SettlementExportTask>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(taskMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<SettlementExportTask, ?, ?> detailOf(Wrapper<SettlementExportTask> wrapper) {
        return (AbstractWrapper<SettlementExportTask, ?, ?>) wrapper;
    }

    /**
     * 从 WHERE 片段取出「某列 比较符 占位符」的绑定值，精确定位而不是靠值搜索。
     */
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

    private static SettlementExportTask task(Integer status) {
        SettlementExportTask task = new SettlementExportTask();
        task.setId(1L);
        task.setTaskNo(TASK_NO);
        task.setAdminId(ADMIN_ID);
        task.setMerchantId(MERCHANT_ID);
        task.setStatusFilter(0);
        task.setPeriodDate(PERIOD_DATE);
        task.setStatus(status);
        task.setRowCount(120);
        task.setFileName(FILE_NAME);
        task.setFilePath(FILE_PATH);
        task.setCreatedAt(CREATED_AT);
        task.setUpdatedAt(CREATED_AT);
        task.setFinishedAt(FINISHED_AT);
        return task;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<SettlementExportTask> page(long current, long size, long total,
                                                    List<SettlementExportTask> records) {
        Page<SettlementExportTask> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> validSettlementStatuses() {
        return Stream.of(
                Arguments.of(0),
                Arguments.of(1),
                Arguments.of((Integer) null));
    }

    private static Stream<Arguments> blankTaskNos() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("   "));
    }
}
