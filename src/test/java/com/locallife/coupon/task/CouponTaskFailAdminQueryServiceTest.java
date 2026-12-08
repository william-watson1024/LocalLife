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
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
 * 运营后台失败明细查询服务的单元测试：普通分页、游标分页（keyset）、导出与 50000 上限。
 * <p>
 * 本类此前零覆盖。`CouponTaskFailPages`/`CouponTaskFailCursor` 用真实实现（不 mock），因此游标编解码、
 * 「首页才 COUNT」、`LIMIT size+1`、keyset `(row_no,id)` 规则都由本测试间接锁定；
 * 只 mock 两个 Mapper 与 `CouponTaskAdminQueryService`/`CouponTaskAdminViews`。
 */
class CouponTaskFailAdminQueryServiceTest {

    private static final Long TASK_ID = 1L;
    private static final Long USER_ID = 7L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final String TASK_NOT_FOUND = "发券任务不存在";

    private CouponTaskFailMapper failMapper;
    private CouponTaskAdminQueryService taskQuery;
    private CouponTaskAdminViews views;
    private CouponTaskFailAdminQueryService service;
    private CouponTaskAdminViews.AdminCouponTaskFailView fixedView;

    /**
     * 三个方法都会构造 LambdaQueryWrapper&lt;CouponTaskFail&gt;（含 keyset 的 and/gt/eq），必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTaskFailTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                CouponTaskFail.class);
    }

    @BeforeEach
    void setUp() {
        failMapper = mock(CouponTaskFailMapper.class);
        taskQuery = mock(CouponTaskAdminQueryService.class);
        views = mock(CouponTaskAdminViews.class);
        service = new CouponTaskFailAdminQueryService(failMapper, taskQuery, views);
        fixedView = new CouponTaskAdminViews.AdminCouponTaskFailView(1, "7", "7", "SOLD_OUT", "库存不足", 1, 0,
                null, CREATED_AT);
        when(taskQuery.requireTask(TASK_ID)).thenReturn(new CouponTask());
        when(views.failView(any())).thenReturn(fixedView);
    }

    // --------------------------------------------------------------- failures

    @Test
    @DisplayName("F-1 正常分页（status 空）：task_id + row_no/id 升序，无 status/user_id 条件")
    void failuresReturnsViews() {
        when(failMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 2, List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 1, null))));

        PageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failures(TASK_ID, null, pageQuery("1", "20"));

        assertEquals(Long.valueOf(2L), result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(List.of(fixedView, fixedView), result.records());
        verify(taskQuery, times(1)).requireTask(TASK_ID);
        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(TASK_ID, conditionValue(wrapper, "task_id", "="));
        assertEquals(List.of("ROW_NO ASC", "ID ASC"), orderByColumns(where));
        assertFalse(hasCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertFalse(hasIsNotNull(where, "user_id"), () -> "status 为空时不加 user_id 条件：" + where);
        verify(views, times(2)).failView(any());
    }

    @Test
    @DisplayName("F-2 待处理 tab（status=0）：同时追加 status=0 与 user_id IS NOT NULL")
    void failuresAddsUserOnlyFilterForOpenStatus() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.failures(TASK_ID, 0, pageQuery("1", "20"));

        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(0, conditionValue(wrapper, "status", "="));
        assertTrue(hasIsNotNull(where, "user_id"), () -> "待处理只看用户级失败：" + where);
    }

    @Test
    @DisplayName("F-3 已解决 tab（status=1）：只加 status 条件，不加 user_id")
    void failuresSkipsUserFilterForResolvedStatus() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.failures(TASK_ID, 1, pageQuery("1", "20"));

        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(1, conditionValue(wrapper, "status", "="));
        assertFalse(hasIsNotNull(where, "user_id"), () -> "已解决 tab 不加 user_id 条件：" + where);
    }

    @Test
    @DisplayName("F-4 任务不存在：NOT_FOUND「发券任务不存在」，不查失败表")
    void failuresRejectsMissingTask() {
        when(taskQuery.requireTask(TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, TASK_NOT_FOUND));

        assertBizError(ResultCode.NOT_FOUND, TASK_NOT_FOUND,
                () -> service.failures(TASK_ID, null, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("F-5 非法状态：PARAM_ERROR「失败状态不正确」，不查失败表（任务已校验过）")
    void failuresRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确",
                () -> service.failures(TASK_ID, status, pageQuery("1", "20")));

        verify(taskQuery, times(1)).requireTask(TASK_ID);
        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("F-6 顺序：任务 404 优先于状态 400")
    void failuresValidatesTaskBeforeStatus() {
        when(taskQuery.requireTask(TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, TASK_NOT_FOUND));

        assertBizError(ResultCode.NOT_FOUND, TASK_NOT_FOUND,
                () -> service.failures(TASK_ID, 9, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("F-7 空页：records=[]、total=0、hasMore=false")
    void failuresReturnsEmptyPage() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failures(TASK_ID, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(Long.valueOf(0L), result.total());
        assertFalse(result.hasMore());
        verify(views, never()).failView(any());
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @MethodSource("pagingCases")
    @DisplayName("F-8 分页钳制：page<1→1、size>100→100、非数字→默认")
    void failuresClampsPaging(String page, String size, long expectedCurrent, long expectedSize) {
        when(failMapper.selectPage(any(), any()))
                .thenReturn(page(expectedCurrent, expectedSize, 0, List.of()));

        service.failures(TASK_ID, null, pageQuery(page, size));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(failMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("F-9 query 为 null：NPE（toPage），任务已校验、不查失败表")
    void failuresFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.failures(TASK_ID, null, null));

        verify(taskQuery, times(1)).requireTask(TASK_ID);
        verifyNoInteractions(failMapper);
    }

    // --------------------------------------------------------- failuresCursor

    @Test
    @DisplayName("C-1 游标首页（无更多）：首页才 COUNT，LIMIT 21，无 nextCursor")
    void cursorFirstPageWithoutMore() {
        when(failMapper.selectCount(any())).thenReturn(2L);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 0, USER_ID)));

        CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failuresCursor(TASK_ID, null, null, pageQuery("1", "20"));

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
    @DisplayName("C-2 游标首页（有更多）：多取 1 行判 hasMore，截断到 size 并给 nextCursor")
    void cursorFirstPageWithMore() {
        List<CouponTaskFail> rows = fails(21);
        when(failMapper.selectCount(any())).thenReturn(100L);
        when(failMapper.selectList(any())).thenReturn(rows);

        CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failuresCursor(TASK_ID, null, null, pageQuery("1", "20"));

        assertEquals(20, result.records().size(), "records 必须截断为 size");
        assertTrue(result.hasMore());
        CouponTaskFail twentieth = rows.get(19);
        assertEquals(cursorOf(twentieth.getRowNo(), twentieth.getId()), result.nextCursor());
        assertEquals(Long.valueOf(100L), result.total());
    }

    @Test
    @DisplayName("C-3 后续页（有效游标）：不 COUNT、total 为 null，keyset (row_no,id) 生效")
    void cursorNextPageUsesKeyset() {
        when(failMapper.selectList(any())).thenReturn(fails(5));

        CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failuresCursor(TASK_ID, null, cursorOf(5, 100L), pageQuery("1", "20"));

        assertNull(result.total(), "后续页不重复 COUNT");
        assertEquals(5, result.records().size());
        assertFalse(result.hasMore());
        assertNull(result.nextCursor());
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
    @ValueSource(strings = {"abc", "::", "!!!not-base64"})
    @DisplayName("C-4 非法游标：PARAM_ERROR「分页游标无效」，不查库")
    void cursorRejectsMalformedCursor(String cursor) {
        assertBizError(ResultCode.PARAM_ERROR, "分页游标无效",
                () -> service.failuresCursor(TASK_ID, null, cursor, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @ParameterizedTest(name = "cursor={0}")
    @MethodSource("outOfRangeCursors")
    @DisplayName("C-5 游标范围非法：rowNo<1 或 id<=0 → 400「分页游标无效」")
    void cursorRejectsOutOfRangeCursor(String cursor) {
        assertBizError(ResultCode.PARAM_ERROR, "分页游标无效",
                () -> service.failuresCursor(TASK_ID, null, cursor, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("C-6 任务不存在：404「发券任务不存在」，不查失败表")
    void cursorRejectsMissingTask() {
        when(taskQuery.requireTask(TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, TASK_NOT_FOUND));

        assertBizError(ResultCode.NOT_FOUND, TASK_NOT_FOUND,
                () -> service.failuresCursor(TASK_ID, null, null, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("C-7 非法状态：400「失败状态不正确」，不查库")
    void cursorRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确",
                () -> service.failuresCursor(TASK_ID, 2, null, pageQuery("1", "20")));

        verifyNoInteractions(failMapper);
    }

    @ParameterizedTest(name = "size={0}")
    @MethodSource("cursorSizeCases")
    @DisplayName("C-8 页大小来自 PageQuery 钳制：500→100（LIMIT 101）、0→20（LIMIT 21）")
    void cursorUsesClampedPageSize(String size, int expectedSize, String expectedLimit) {
        when(failMapper.selectCount(any())).thenReturn(0L);
        when(failMapper.selectList(any())).thenReturn(List.of());

        CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failuresCursor(TASK_ID, null, null, pageQuery("1", size));

        assertEquals(expectedSize, result.size());
        String where = captureListWrapper().getSqlSegment();
        assertTrue(where.trim().toUpperCase().endsWith(expectedLimit), () -> "LIMIT 不符：" + where);
    }

    @Test
    @DisplayName("C-9 空结果：records=[]、total=0、hasMore=false、nextCursor=null")
    void cursorReturnsEmptyPage() {
        when(failMapper.selectCount(any())).thenReturn(0L);
        when(failMapper.selectList(any())).thenReturn(List.of());

        CursorPageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failuresCursor(TASK_ID, null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(Long.valueOf(0L), result.total());
        assertFalse(result.hasMore());
        assertNull(result.nextCursor());
    }

    // ------------------------------------------------------------ allFailures

    @Test
    @DisplayName("E-1 导出取数（status 空）：返回实体、LIMIT 50001、无 status/user_id 条件")
    void allFailuresReturnsEntities() {
        List<CouponTaskFail> rows = List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 1, null),
                fail(3, 102L, 0, 8L));
        when(failMapper.selectList(any())).thenReturn(rows);

        List<CouponTaskFail> result = service.allFailures(TASK_ID, null);

        assertEquals(rows, result);
        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(TASK_ID, conditionValue(wrapper, "task_id", "="));
        assertEquals(List.of("ROW_NO ASC", "ID ASC"), orderByColumns(where));
        assertTrue(where.trim().toUpperCase().endsWith("LIMIT 50001"), () -> "导出上限探测：" + where);
        assertFalse(hasCondition(where, "status"), () -> "无 status 条件：" + where);
        assertFalse(hasIsNotNull(where, "user_id"), () -> "无 user_id 条件：" + where);
    }

    @Test
    @DisplayName("E-2 导出待处理（status=0）：追加 status=0 与 user_id IS NOT NULL")
    void allFailuresFiltersOpenUsers() {
        when(failMapper.selectList(any())).thenReturn(List.of());

        service.allFailures(TASK_ID, 0);

        AbstractWrapper<CouponTaskFail, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(0, conditionValue(wrapper, "status", "="));
        assertTrue(hasIsNotNull(where, "user_id"), () -> "待处理只看用户级失败：" + where);
    }

    @Test
    @DisplayName("E-3 超过导出上限：PARAM_ERROR「导出失败名单超过 50000 条，请缩小范围」")
    void allFailuresRejectsOverLimit() {
        when(failMapper.selectList(any())).thenReturn(fails(50001));

        assertBizError(ResultCode.PARAM_ERROR, "导出失败名单超过 50000 条，请缩小范围",
                () -> service.allFailures(TASK_ID, null));
    }

    @Test
    @DisplayName("E-4 恰好等于上限：50000 条正常返回")
    void allFailuresAcceptsExactLimit() {
        List<CouponTaskFail> rows = fails(50000);
        when(failMapper.selectList(any())).thenReturn(new ArrayList<>(rows));

        assertEquals(50000, service.allFailures(TASK_ID, null).size());
    }

    @Test
    @DisplayName("E-5 任务不存在：404「发券任务不存在」，不查失败表")
    void allFailuresRejectsMissingTask() {
        when(taskQuery.requireTask(TASK_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, TASK_NOT_FOUND));

        assertBizError(ResultCode.NOT_FOUND, TASK_NOT_FOUND, () -> service.allFailures(TASK_ID, null));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("E-6 非法状态：400「失败状态不正确」，不查库")
    void allFailuresRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "失败状态不正确", () -> service.allFailures(TASK_ID, 2));

        verifyNoInteractions(failMapper);
    }

    // -------------------------------------------------------------------- 契约

    @Test
    @DisplayName("T-1 视图组装委托：failView 每行调用 1 次，本类不自行拼字段")
    void failuresDelegatesViewAssembly() {
        when(failMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 3, List.of(fail(1, 100L, 0, USER_ID), fail(2, 101L, 0, USER_ID),
                        fail(3, 102L, 0, USER_ID))));

        PageResult<CouponTaskAdminViews.AdminCouponTaskFailView> result =
                service.failures(TASK_ID, null, pageQuery("1", "20"));

        verify(views, times(3)).failView(any());
        assertEquals(3, result.records().size());
    }

    @Test
    @DisplayName("T-2 无关键词/时间范围（现状锁定）：wrapper 不含 LIKE 与 created_at 过滤")
    void failuresHaveNoKeywordOrDateFilters() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.failures(TASK_ID, 0, pageQuery("1", "20"));

        String where = capturePageWrapper().getSqlSegment();
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "没有关键词过滤：" + where);
        assertFalse(where.toUpperCase().contains("CREATED_AT"), () -> "没有时间范围过滤：" + where);
    }

    @Test
    @DisplayName("T-3 只读：failMapper 只被三条查询调用，绝不写库")
    void serviceIsReadOnly() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(failMapper.selectCount(any())).thenReturn(0L);
        when(failMapper.selectList(any())).thenReturn(List.of());

        service.failures(TASK_ID, null, pageQuery("1", "20"));
        service.failuresCursor(TASK_ID, null, null, pageQuery("1", "20"));
        service.allFailures(TASK_ID, null);

        verify(failMapper, times(1)).selectPage(any(), any());
        verify(failMapper, times(1)).selectCount(any());
        verify(failMapper, times(2)).selectList(any());
        verify(failMapper, never()).insert(any(CouponTaskFail.class));
        verify(failMapper, never()).update(any(), any());
        verify(failMapper, never()).delete(any());
        verifyNoMoreInteractions(failMapper);
    }

    @Test
    @DisplayName("T-4 每个方法都先 requireTask：三次调用共 3 次")
    void everyMethodRequiresTaskFirst() {
        when(failMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(failMapper.selectCount(any())).thenReturn(0L);
        when(failMapper.selectList(any())).thenReturn(List.of());

        service.failures(TASK_ID, null, pageQuery("1", "20"));
        service.failuresCursor(TASK_ID, null, null, pageQuery("1", "20"));
        service.allFailures(TASK_ID, null);

        verify(taskQuery, times(3)).requireTask(TASK_ID);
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

    /**
     * 用真实编码器生成游标，保证与生产实现同源。
     */
    private static String cursorOf(int rowNo, long id) {
        return new CouponTaskFailCursor(rowNo, id).encode();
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

    private static Stream<Arguments> pagingCases() {
        return Stream.of(
                Arguments.of("0", "1000", 1L, 100L),
                Arguments.of("abc", "xyz", 1L, 20L));
    }

    private static Stream<Arguments> outOfRangeCursors() {
        return Stream.of(
                Arguments.of(cursorOf(0, 5L)),
                Arguments.of(cursorOf(5, 0L)));
    }

    private static Stream<Arguments> cursorSizeCases() {
        return Stream.of(
                Arguments.of("500", 100, "LIMIT 101"),
                Arguments.of("0", 20, "LIMIT 21"));
    }
}
