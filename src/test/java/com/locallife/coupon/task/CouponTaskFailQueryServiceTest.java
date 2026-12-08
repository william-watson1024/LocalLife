package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
import static org.mockito.Mockito.when;

/**
 * 商户端失败明细查询服务的单元测试：普通分页、游标分页、导出取数与导出编排。
 * <p>
 * 本类此前零覆盖。与管理端的差异是矩阵重点：① 归属走 `CouponTaskService#detail(merchantId, taskId)`（商户匹配）；
 * ② 返回**实体** `CouponTaskFail`（不是视图）；③ `allFailures`/`export` **无 50000 上限**；
 * ④ `export` 正常路径 `detail` 调 **2 次**（自身 1 次 + `allFailures` 内 1 次），status 非法时也是 2 次后才报错。
 * `CouponTaskFailPages`/`CouponTaskFailCursor` 用真实实现（不 mock）。
 */
class CouponTaskFailQueryServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final Long TASK_ID = 1L;
    private static final Long USER_ID = 7L;
    private static final String TASK_NO = "CT1";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private CouponTaskService taskService;
    private CouponTaskFailMapper failMapper;
    private CouponTaskFailQueryService service;
    private CouponTask task;

    /**
     * 四个方法都会构造 LambdaQueryWrapper&lt;CouponTaskFail&gt;（含游标 keyset），必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTaskFailTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                CouponTaskFail.class);
    }

    @BeforeEach
    void setUp() {
        taskService = mock(CouponTaskService.class);
        failMapper = mock(CouponTaskFailMapper.class);
        service = new CouponTaskFailQueryService(taskService, failMapper);
        task = task();
        when(taskService.detail(MERCHANT_ID, TASK_ID)).thenReturn(task);
    }

    // -------------------------------------------------------------- failures

    @Test
    @DisplayName("F-1 正常分页：返回实体、task_id + row_no/id 升序，无 status/user_id 条件")
    void failuresReturnsEntities() {
        CouponTaskFail first = fail(1, 100L, 0, USER_ID);
        CouponTaskFail second = fail(2, 101L, 1, null);
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<CouponTaskFail> result = service.failures(MERCHANT_ID, TASK_ID, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
        verify(taskService, times(1)).detail(MERCHANT_ID, TASK_ID);
        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(TASK_ID, conditionValue(wrapper, "task_id", "="));
        assertEquals(List.of("ROW_NO ASC", "ID ASC"), orderByColumns(where));
        assertFalse(hasCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertFalse(hasIsNotNull(where, "user_id"), () -> "status 为空时不加 user_id 条件：" + where);
    }

    @Test
    @DisplayName("F-2 待处理 tab（status=0）：status=0 且追加 user_id IS NOT NULL")
    void failuresAddsUserFilterForOpenStatus() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.failures(MERCHANT_ID, TASK_ID, 0, pageQuery("1", "20"));

        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(0, conditionValue(wrapper, "status", "="));
        assertTrue(hasIsNotNull(where, "user_id"), () -> "待处理只看用户级失败：" + where);
    }

    @Test
    @DisplayName("F-3 已解决 tab（status=1）：不含 user_id 条件")
    void failuresSkipsUserFilterForResolvedStatus() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.failures(MERCHANT_ID, TASK_ID, 1, pageQuery("1", "20"));

        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(1, conditionValue(wrapper, "status", "="));
        assertFalse(hasIsNotNull(where, "user_id"), () -> "已解决 tab 不加 user_id 条件：" + where);
    }

    @Test
    @DisplayName("F-4 任务不存在/非本店：404「发券任务不存在」，不查失败表")
    void failuresRejectsForeignTask() {
        when(taskService.detail(MERCHANT_ID, TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "发券任务不存在"));

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.failures(MERCHANT_ID, TASK_ID, null, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("F-5 非法状态：400「失败状态不正确」，不查失败表（归属已校验 1 次）")
    void failuresRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确",
                () -> service.failures(MERCHANT_ID, TASK_ID, status, pageQuery("1", "20")));

        verify(taskService, times(1)).detail(MERCHANT_ID, TASK_ID);
        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("F-6 顺序：归属 404 优先于状态 400")
    void failuresValidatesOwnershipBeforeStatus() {
        when(taskService.detail(MERCHANT_ID, TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "发券任务不存在"));

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.failures(MERCHANT_ID, TASK_ID, 9, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("F-7 空页：records=[]、total=0、hasMore=false")
    void failuresReturnsEmptyPage() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<CouponTaskFail> result = service.failures(MERCHANT_ID, TASK_ID, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
    }

    @Test
    @DisplayName("F-8 分页钳制：PageQuery(0,1000) 传出 Page 为 1/100")
    void failuresClampsPaging() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        service.failures(MERCHANT_ID, TASK_ID, null, pageQuery("0", "1000"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(failMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("F-8b query 为 null：NPE（toPage），归属已 1 次、不查失败表")
    void failuresFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.failures(MERCHANT_ID, TASK_ID, null, null));

        verify(taskService, times(1)).detail(MERCHANT_ID, TASK_ID);
        verifyNoInteractions(failMapper);
    }

    // --------------------------------------------------------- failuresCursor

    @Test
    @DisplayName("C-1 游标首页（无更多）：首页才 COUNT，LIMIT 21，无 nextCursor")
    void cursorFirstPageWithoutMore() {
        when(failMapper.selectCount(any())).thenReturn(2L);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 0, USER_ID)));

        CursorPageResult<CouponTaskFail> result =
                service.failuresCursor(MERCHANT_ID, TASK_ID, null, null, pageQuery("1", "20"));

        assertEquals(Long.valueOf(2L), result.total());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertNull(result.nextCursor());
        assertEquals(2, result.records().size());
        verify(failMapper, times(1)).selectCount(any());
        String where = captureListWrapper().getSqlSegment();
        assertTrue(where.trim().toUpperCase().endsWith("LIMIT 21"), () -> "LIMIT = size+1：" + where);
    }

    @Test
    @DisplayName("C-2 游标首页（有更多）：多取 1 行判 hasMore、截断到 size、给 nextCursor")
    void cursorFirstPageWithMore() {
        List<CouponTaskFail> rows = fails(21);
        when(failMapper.selectCount(any())).thenReturn(100L);
        when(failMapper.selectList(any())).thenReturn(rows);

        CursorPageResult<CouponTaskFail> result =
                service.failuresCursor(MERCHANT_ID, TASK_ID, null, null, pageQuery("1", "20"));

        assertEquals(20, result.records().size(), "records 必须截断为 size");
        assertTrue(result.hasMore());
        CouponTaskFail twentieth = rows.get(19);
        assertEquals(cursorOf(twentieth.getRowNo(), twentieth.getId()), result.nextCursor());
        assertEquals(Long.valueOf(100L), result.total());
    }

    @Test
    @DisplayName("C-3 后续页：不 COUNT、total=null，keyset (row_no,id) 生效")
    void cursorNextPageUsesKeyset() {
        when(failMapper.selectList(any())).thenReturn(fails(5));

        CursorPageResult<CouponTaskFail> result =
                service.failuresCursor(MERCHANT_ID, TASK_ID, null, cursorOf(5, 100L), pageQuery("1", "20"));

        assertNull(result.total(), "后续页不重复 COUNT");
        assertEquals(5, result.records().size());
        verify(failMapper, never()).selectCount(any());
        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasComparison(where, "row_no", ">"), () -> "keyset 应含 row_no >：" + where);
        assertTrue(hasCondition(where, "row_no"), () -> "keyset 应含 row_no =：" + where);
        assertTrue(hasComparison(where, "id", ">"), () -> "keyset 应含 id >：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(params.containsValue(5), () -> "rowNo 应绑定 5：" + params);
        assertTrue(params.containsValue(100L), () -> "id 应绑定 100：" + params);
        assertTrue(where.trim().toUpperCase().endsWith("LIMIT 21"), () -> "LIMIT = size+1：" + where);
    }

    @ParameterizedTest(name = "cursor={0}")
    @ValueSource(strings = {"abc", "::", "!!!"})
    @DisplayName("C-4 非法游标：400「分页游标无效」，不查失败表")
    void cursorRejectsMalformedCursor(String cursor) {
        assertBizError(ResultCode.PARAM_ERROR, "分页游标无效",
                () -> service.failuresCursor(MERCHANT_ID, TASK_ID, null, cursor, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @ParameterizedTest(name = "cursor={0}")
    @ValueSource(strings = {"", "   "})
    @DisplayName("C-5 空白游标：视为首页，仍走 COUNT 且 total 非 null")
    void cursorTreatsBlankCursorAsFirstPage(String cursor) {
        when(failMapper.selectCount(any())).thenReturn(0L);
        when(failMapper.selectList(any())).thenReturn(List.of());

        CursorPageResult<CouponTaskFail> result =
                service.failuresCursor(MERCHANT_ID, TASK_ID, null, cursor, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(Long.valueOf(0L), result.total(), "首页 total 必须非 null");
        verify(failMapper, times(1)).selectCount(any());
    }

    @Test
    @DisplayName("C-6 任务不存在：404「发券任务不存在」，不查失败表")
    void cursorRejectsForeignTask() {
        when(taskService.detail(MERCHANT_ID, TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "发券任务不存在"));

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.failuresCursor(MERCHANT_ID, TASK_ID, null, null, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("C-7 非法状态：400「失败状态不正确」，不查库")
    void cursorRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确",
                () -> service.failuresCursor(MERCHANT_ID, TASK_ID, 2, null, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("C-8 返回实体不做映射：records 元素与 mapper 返回同一引用")
    void cursorReturnsSameEntityReferences() {
        CouponTaskFail first = fail(1, 100L, 0, USER_ID);
        CouponTaskFail second = fail(2, 101L, 0, USER_ID);
        when(failMapper.selectCount(any())).thenReturn(2L);
        when(failMapper.selectList(any())).thenReturn(List.of(first, second));

        CursorPageResult<CouponTaskFail> result =
                service.failuresCursor(MERCHANT_ID, TASK_ID, null, null, pageQuery("1", "20"));

        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
    }

    // ------------------------------------------------------ allFailures/export

    @Test
    @DisplayName("E-1 allFailures 正常：返回实体、row_no/id 升序、**无 LIMIT**（与管理端不同）")
    void allFailuresReturnsEverything() {
        List<CouponTaskFail> rows = List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 1, null),
                fail(3, 102L, 0, 8L));
        when(failMapper.selectList(any())).thenReturn(rows);

        List<CouponTaskFail> result = service.allFailures(MERCHANT_ID, TASK_ID, null);

        assertEquals(rows, result);
        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(TASK_ID, conditionValue(wrapper, "task_id", "="));
        assertEquals(List.of("ROW_NO ASC", "ID ASC"), orderByColumns(where));
        assertFalse(where.toUpperCase().contains("LIMIT"), () -> "商户端导出无 LIMIT：" + where);
    }

    @Test
    @DisplayName("E-2 allFailures 待处理：status=0 且追加 user_id IS NOT NULL")
    void allFailuresFiltersOpenUsers() {
        when(failMapper.selectList(any())).thenReturn(List.of());

        service.allFailures(MERCHANT_ID, TASK_ID, 0);

        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(0, conditionValue(wrapper, "status", "="));
        assertTrue(hasIsNotNull(where, "user_id"), () -> "待处理只看用户级失败：" + where);
    }

    @Test
    @DisplayName("E-3 导出无 50000 上限（锁定差异）：50001 行照常返回")
    void allFailuresHasNoExportLimit() {
        when(failMapper.selectList(any())).thenReturn(fails(50001));

        assertEquals(50001, service.allFailures(MERCHANT_ID, TASK_ID, null).size());
        verify(failMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("E-4 allFailures 任务不存在：404，不查失败表")
    void allFailuresRejectsForeignTask() {
        when(taskService.detail(MERCHANT_ID, TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "发券任务不存在"));

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.allFailures(MERCHANT_ID, TASK_ID, null));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("E-5 allFailures 非法状态：400，不查库")
    void allFailuresRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确",
                () -> service.allFailures(MERCHANT_ID, TASK_ID, 2));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("E-6 export 正常：detail 2 次（自身 + allFailures 内）、selectList 1 次")
    void exportReturnsTaskNoAndRows() {
        List<CouponTaskFail> rows = new ArrayList<>(List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 0, USER_ID)));
        when(failMapper.selectList(any())).thenReturn(rows);

        CouponTaskFailQueryService.ExportRows export = service.export(MERCHANT_ID, TASK_ID, null);

        assertEquals(TASK_NO, export.taskNo());
        assertEquals(2, export.rows().size());
        verify(taskService, times(2)).detail(MERCHANT_ID, TASK_ID);
        verify(failMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("E-7 export 任务不存在：404，detail 仅 1 次、不进入 allFailures")
    void exportRejectsForeignTask() {
        when(taskService.detail(MERCHANT_ID, TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "发券任务不存在"));

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.export(MERCHANT_ID, TASK_ID, null));

        verify(taskService, times(1)).detail(MERCHANT_ID, TASK_ID);
        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("E-8 export 非法状态：detail 已被调 2 次后才报 400，selectList 0 次")
    void exportValidatesStatusAfterSecondDetail() {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确",
                () -> service.export(MERCHANT_ID, TASK_ID, 2));

        verify(taskService, times(2)).detail(MERCHANT_ID, TASK_ID);
        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("E-9 export 返回结构：taskNo 来自任务，rows 与 allFailures 同一引用")
    void exportReusesAllFailuresRows() {
        List<CouponTaskFail> rows = new ArrayList<>(List.of(fail(1, 100L, 0, USER_ID)));
        when(failMapper.selectList(any())).thenReturn(rows);

        assertSame(rows, service.export(MERCHANT_ID, TASK_ID, null).rows());
    }

    @Test
    @DisplayName("E-10 export 不做视图映射：rows 是含内部字段的实体")
    void exportReturnsEntities() {
        CouponTaskFail fail = fail(1, 100L, 0, USER_ID);
        fail.setRootTaskId(1L);
        fail.setResolvedByTaskId(9L);
        when(failMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(fail)));

        CouponTaskFail exported = service.export(MERCHANT_ID, TASK_ID, null).rows().get(0);

        assertSame(fail, exported);
        assertEquals(USER_ID, exported.getUserId());
        assertEquals("7", exported.getInputValue());
        assertEquals(Long.valueOf(9L), exported.getResolvedByTaskId());
        assertEquals(Long.valueOf(1L), exported.getRootTaskId());
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<CouponTaskFail, ?, ?> capturePageWrapper() {
        ArgumentCaptor<Wrapper<CouponTaskFail>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(failMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<CouponTaskFail, ?, ?>) wrapperCaptor.getValue();
    }

    private AbstractWrapper<CouponTaskFail, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<CouponTaskFail>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(failMapper, times(1)).selectList(wrapperCaptor.capture());
        return (AbstractWrapper<CouponTaskFail, ?, ?>) wrapperCaptor.getValue();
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

    private static boolean hasComparison(String where, String column, String operator) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*" + Pattern.quote(operator)
                        + "\\s*#\\{", Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static boolean hasIsNotNull(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+IS\\s+NOT\\s+NULL",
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

    private static String cursorOf(int rowNo, long id) {
        return new CouponTaskFailCursor(rowNo, id).encode();
    }

    private static CouponTask task() {
        CouponTask task = new CouponTask();
        task.setId(TASK_ID);
        task.setTaskNo(TASK_NO);
        task.setMerchantId(MERCHANT_ID);
        return task;
    }

    private static CouponTaskFail fail(int rowNo, Long id, Integer status, Long userId) {
        CouponTaskFail fail = new CouponTaskFail();
        fail.setId(id);
        fail.setTaskId(TASK_ID);
        fail.setRowNo(rowNo);
        fail.setStatus(status);
        fail.setUserId(userId);
        fail.setInputValue("7");
        fail.setReasonCode("SOLD_OUT");
        fail.setReason("库存不足");
        fail.setAttemptCount(1);
        fail.setCreatedAt(CREATED_AT);
        return fail;
    }

    private static List<CouponTaskFail> fails(int count) {
        List<CouponTaskFail> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(fail(i + 1, 100L + i, 0, USER_ID));
        }
        return rows;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<CouponTaskFail> page(long current, long size, long total, List<CouponTaskFail> records) {
        Page<CouponTaskFail> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }
}
