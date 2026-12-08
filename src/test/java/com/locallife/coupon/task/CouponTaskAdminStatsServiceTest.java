package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 定向发券管理端统计服务的单元测试：失败任务三维度指标、列表批量未处理失败数、详情未处理/已解决计数。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 失败口径 `status IN (2,4,5)`、`merchants` 去重商家数、`last24h` 用 DB `NOW()`；
 * ② `from/to` 是**双闭区间**（与其它列表的半开口径不同）；③ 聚合值只认 `Number`，缺 key/非数字兜 0；
 * ④ 批量未处理失败数一次 GROUP BY（断言被查 task_id 集合），不随行数增加查询次数。
 */
class CouponTaskAdminStatsServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 2, 0, 0);

    private CouponTaskMapper taskMapper;
    private CouponTaskFailMapper failMapper;
    private CouponTaskAdminStatsService service;

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        failMapper = mock(CouponTaskFailMapper.class);
        service = new CouponTaskAdminStatsService(taskMapper, failMapper);
        when(taskMapper.selectMaps(any())).thenReturn(List.of(row(3L, 2L, 1L)));
    }

    // ------------------------------------------------------------------ stats

    @Test
    @DisplayName("S-1 正常统计：失败口径 IN(2,4,5)、去重商家、24h 用 DB NOW()，无任何过滤")
    void statsCountsFailedTasks() {
        CouponTaskAdminStatsService.AdminCouponTaskStats stats = service.stats(null, null, null, null);

        assertEquals(new CouponTaskAdminStatsService.AdminCouponTaskStats(3L, 2L, 1L), stats);
        verify(taskMapper, times(1)).selectMaps(any());
        QueryWrapper<CouponTask> wrapper = captureTaskWrapper();
        String select = wrapper.getSqlSelect();
        assertTrue(select.contains("COUNT(*) AS failed_tasks"), () -> "应统计失败任务数：" + select);
        assertTrue(select.contains("COUNT(DISTINCT merchant_id)"), () -> "商家数应去重：" + select);
        assertTrue(select.contains("COALESCE(SUM(CASE WHEN finished_at >= DATE_SUB(NOW(), INTERVAL 24 HOUR)"),
                () -> "last24h 应使用 DB 时钟：" + select);
        String where = wrapper.getSqlSegment();
        assertTrue(where.toUpperCase().contains("STATUS IN"), () -> "应含失败状态 IN：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(params.containsValue(2) && params.containsValue(4) && params.containsValue(5),
                () -> "IN 应绑定 2/4/5：" + params);
        assertFalse(hasCondition(where, "merchant_id"), () -> "无 merchantId 过滤：" + where);
        assertFalse(where.toUpperCase().contains("FINISHED_AT"), () -> "无时间过滤：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词过滤：" + where);
    }

    @Test
    @DisplayName("S-2 四个过滤全开：merchant_id、双闭 finished_at、task_no/title 两列 LIKE")
    void statsAppliesAllFilters() {
        service.stats(MERCHANT_ID, " 任务A ", FROM, TO);

        QueryWrapper<CouponTask> wrapper = captureTaskWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        assertEquals(FROM, conditionValue(wrapper, "finished_at", ">="));
        assertEquals(TO, conditionValue(wrapper, "finished_at", "<="), "to 是闭区间（<=）而不是右开");
        assertTrue(hasLike(where, "task_no"), () -> "应含 task_no LIKE：" + where);
        assertTrue(hasLike(where, "title"), () -> "应含 title LIKE：" + where);
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(compact.contains("(TASK_NOLIKE") && compact.contains("ORTITLELIKE"),
                () -> "两列应在同一括号内 OR：" + where);
        assertEquals(2, paramsOf(wrapper).values().stream().filter("%任务A%"::equals).count(),
                () -> "两个 LIKE 各绑一个 trim 后的关键词：" + paramsOf(wrapper));
        assertFalse(paramsOf(wrapper).containsValue(" 任务A "));
    }

    @Test
    @DisplayName("S-3 空结果：三项均为 0，不抛异常")
    void statsTreatsEmptyResultAsZero() {
        when(taskMapper.selectMaps(any())).thenReturn(List.of());

        assertEquals(new CouponTaskAdminStatsService.AdminCouponTaskStats(0L, 0L, 0L),
                service.stats(null, null, null, null));
    }

    @Test
    @DisplayName("S-4 selectMaps 返回 null（mock 边界）：抛 NPE，不静默返回 0")
    void statsFailsWhenSelectMapsReturnsNull() {
        when(taskMapper.selectMaps(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.stats(null, null, null, null));
    }

    @Test
    @DisplayName("S-5 行里缺 key：缺失项取 0")
    void statsTreatsMissingKeysAsZero() {
        Map<String, Object> partial = new HashMap<>();
        partial.put("failed_tasks", 3L);
        when(taskMapper.selectMaps(any())).thenReturn(List.of(partial));

        assertEquals(new CouponTaskAdminStatsService.AdminCouponTaskStats(3L, 0L, 0L),
                service.stats(null, null, null, null));
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("nonNumericValueCases")
    @DisplayName("S-6 值不是 Number：该字段兜 0（不抛 ClassCastException）")
    void statsTreatsNonNumericValuesAsZero(Map<String, Object> row, CouponTaskAdminStatsService.AdminCouponTaskStats expected) {
        when(taskMapper.selectMaps(any())).thenReturn(List.of(row));

        assertEquals(expected, service.stats(null, null, null, null));
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("numericValueCases")
    @DisplayName("S-7 大整数类型：Long 与 BigInteger 都走 longValue()")
    void statsConvertsNumericValues(Map<String, Object> row, CouponTaskAdminStatsService.AdminCouponTaskStats expected) {
        when(taskMapper.selectMaps(any())).thenReturn(List.of(row));

        assertEquals(expected, service.stats(null, null, null, null));
    }

    @ParameterizedTest(name = "keyword={0}")
    @MethodSource("blankKeywords")
    @DisplayName("S-8 关键词空白：不加 LIKE，仍只查一次")
    void statsSkipsBlankKeyword(String keyword) {
        service.stats(null, keyword, null, null);

        QueryWrapper<CouponTask> wrapper = captureTaskWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "空白关键词不应加 LIKE：" + where);
        assertTrue(paramsOf(wrapper).values().stream().noneMatch(String.class::isInstance),
                () -> "不应绑定字符串参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("S-9 关键词 trim：LIKE 参数不含首尾空白")
    void statsTrimsKeyword() {
        service.stats(null, "  abc  ", null, null);

        Map<String, Object> params = paramsOf(captureTaskWrapper());
        assertEquals(2, params.values().stream().filter("%abc%"::equals).count(), () -> "应为 %abc%：" + params);
        assertFalse(params.containsValue("  abc  "));
    }

    @Test
    @DisplayName("S-10 关键词超长：PARAM_ERROR「关键词过长」，不查库")
    void statsRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "关键词过长",
                () -> service.stats(null, "k".repeat(65), null, null));

        verifyNoInteractions(taskMapper, failMapper);
    }

    @Test
    @DisplayName("S-11 时间范围非法：PARAM_ERROR「时间范围不正确」，不查库")
    void statsRejectsInvertedRange() {
        assertBizError(ResultCode.PARAM_ERROR, "时间范围不正确",
                () -> service.stats(null, null, TO, FROM));

        verifyNoInteractions(taskMapper, failMapper);
    }

    @Test
    @DisplayName("S-12 时间范围相等：允许，两端绑定同一值")
    void statsAcceptsEqualRange() {
        service.stats(null, null, FROM, FROM);

        QueryWrapper<CouponTask> wrapper = captureTaskWrapper();
        assertEquals(FROM, conditionValue(wrapper, "finished_at", ">="));
        assertEquals(FROM, conditionValue(wrapper, "finished_at", "<="));
    }

    @Test
    @DisplayName("S-13 校验顺序：关键词先于时间范围")
    void statsValidatesKeywordBeforeRange() {
        assertBizError(ResultCode.PARAM_ERROR, "关键词过长",
                () -> service.stats(null, "k".repeat(65), TO, FROM));

        verifyNoInteractions(taskMapper);
    }

    // ---------------------------------------------------------- openFailCounts

    @Test
    @DisplayName("O-1 批量未处理失败数：一次 GROUP BY，返回 taskId→计数")
    void openFailCountsGroupsByTask() {
        when(failMapper.selectMaps(any())).thenReturn(List.of(failRow(1L, 3L), failRow(2L, 5L)));

        Map<Long, Long> counts = service.openFailCounts(List.of(task(1L), task(2L)));

        assertEquals(Map.of(1L, 3L, 2L, 5L), counts);
        QueryWrapper<CouponTaskFail> wrapper = captureFailWrapper();
        String select = wrapper.getSqlSelect();
        assertTrue(select.contains("COUNT(*) AS cnt"), () -> "应选出每任务计数：" + select);
        String where = wrapper.getSqlSegment();
        assertTrue(where.toUpperCase().contains("TASK_ID IN"), () -> "应含 task_id IN：" + where);
        assertEquals(0, conditionValue(wrapper, "status", "="));
        assertTrue(where.toUpperCase().contains("USER_ID IS NOT NULL"),
                () -> "只统计用户级失败（user_id 非空）：" + where);
        assertTrue(where.toUpperCase().contains("GROUP BY TASK_ID"),
                () -> "必须一次 GROUP BY 而不是逐单查：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(params.containsValue(1L) && params.containsValue(2L),
                () -> "IN 应绑定被查的两个 taskId：" + params);
    }

    @Test
    @DisplayName("O-2 空列表：返回空 Map，不查库")
    void openFailCountsSkipsEmptyTasks() {
        assertEquals(Map.of(), service.openFailCounts(List.of()));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("O-3 tasks 为 null：抛 NPE（tasks.stream）")
    void openFailCountsFailsOnNullTasks() {
        assertThrows(NullPointerException.class, () -> service.openFailCounts(null));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("O-4 id 全为 null：返回空 Map，不查库")
    void openFailCountsSkipsNullIds() {
        assertEquals(Map.of(), service.openFailCounts(List.of(task(null), task(null))));

        verifyNoInteractions(failMapper);
    }

    @Test
    @DisplayName("O-5 查询返回 null（mock 边界）：抛 NPE")
    void openFailCountsFailsWhenRowsNull() {
        when(failMapper.selectMaps(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.openFailCounts(List.of(task(1L))));
    }

    @Test
    @DisplayName("O-6 行值非 Number：该行被跳过，返回空 Map")
    void openFailCountsSkipsNonNumericRows() {
        Map<String, Object> invalid = new HashMap<>();
        invalid.put("task_id", "1");
        invalid.put("cnt", "3");
        when(failMapper.selectMaps(any())).thenReturn(List.of(invalid));

        assertEquals(Map.of(), service.openFailCounts(List.of(task(1L))));
    }

    @Test
    @DisplayName("O-7 行缺 cnt：跳过该行，返回空 Map")
    void openFailCountsSkipsRowsWithoutCount() {
        Map<String, Object> missingCount = new HashMap<>();
        missingCount.put("task_id", 1L);
        when(failMapper.selectMaps(any())).thenReturn(List.of(missingCount));

        assertEquals(Map.of(), service.openFailCounts(List.of(task(1L))));
    }

    // -------------------------------------------------------- 单任务失败计数

    @Test
    @DisplayName("P-1 详情未处理数：直接转调 countOpenUsers")
    void countOpenFailDelegates() {
        when(failMapper.countOpenUsers(1L)).thenReturn(7);

        assertEquals(7L, service.countOpenFail(1L));
        verify(failMapper, times(1)).countOpenUsers(1L);
    }

    @Test
    @DisplayName("P-2 详情已解决数：直接转调 countResolved")
    void countResolvedFailDelegates() {
        when(failMapper.countResolved(1L)).thenReturn(4);

        assertEquals(4L, service.countResolvedFail(1L));
        verify(failMapper, times(1)).countResolved(1L);
    }

    @Test
    @DisplayName("P-3 taskId 为 null：不校验，原样下传，返回值原样")
    void countOpenFailPassesNullTaskId() {
        when(failMapper.countOpenUsers(null)).thenReturn(0);

        assertEquals(0L, service.countOpenFail(null));
        verify(failMapper, times(1)).countOpenUsers(null);
    }

    @Test
    @DisplayName("P-4 Mapper 异常传播：原样抛出，不包装")
    void countResolvedFailPropagatesFailure() {
        RuntimeException failure = new RuntimeException("db");
        when(failMapper.countResolved(1L)).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.countResolvedFail(1L));

        assertSame(failure, thrown);
    }

    // ---------------------------------------------------------------- helpers

    private QueryWrapper<CouponTask> captureTaskWrapper() {
        ArgumentCaptor<Wrapper<CouponTask>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(taskMapper, times(1)).selectMaps(wrapperCaptor.capture());
        return (QueryWrapper<CouponTask>) wrapperCaptor.getValue();
    }

    private QueryWrapper<CouponTaskFail> captureFailWrapper() {
        ArgumentCaptor<Wrapper<CouponTaskFail>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(failMapper, times(1)).selectMaps(wrapperCaptor.capture());
        return (QueryWrapper<CouponTaskFail>) wrapperCaptor.getValue();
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

    private static boolean hasLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\s+(?:\\?|#\\{)",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    /**
     * 统计 SQL 的别名固定为 failed_tasks / merchants / last_24h，这里按同一张表构造一行。
     */
    private static Map<String, Object> row(Object failedTasks, Object merchants, Object last24h) {
        Map<String, Object> row = new HashMap<>();
        row.put("failed_tasks", failedTasks);
        row.put("merchants", merchants);
        row.put("last_24h", last24h);
        return row;
    }

    /**
     * openFailCounts 的 GROUP BY 行：task_id + cnt 两个别名。
     */
    private static Map<String, Object> failRow(Object taskId, Object count) {
        Map<String, Object> row = new HashMap<>();
        row.put("task_id", taskId);
        row.put("cnt", count);
        return row;
    }

    private static CouponTask task(Long id) {
        CouponTask task = new CouponTask();
        task.setId(id);
        return task;
    }

    private static Stream<Arguments> nonNumericValueCases() {
        return Stream.of(
                Arguments.of(row("3", 2L, 1L), new CouponTaskAdminStatsService.AdminCouponTaskStats(0L, 2L, 1L)),
                Arguments.of(row(3L, 2L, null), new CouponTaskAdminStatsService.AdminCouponTaskStats(3L, 2L, 0L)));
    }

    private static Stream<Arguments> numericValueCases() {
        return Stream.of(
                Arguments.of(row(3L, 2L, 1L), new CouponTaskAdminStatsService.AdminCouponTaskStats(3L, 2L, 1L)),
                Arguments.of(row(BigInteger.valueOf(3), BigInteger.valueOf(2), BigInteger.ONE),
                        new CouponTaskAdminStatsService.AdminCouponTaskStats(3L, 2L, 1L)));
    }

    private static Stream<Arguments> blankKeywords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("   "));
    }
}
