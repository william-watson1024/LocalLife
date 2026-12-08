package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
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
import java.util.Arrays;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 运营后台发券任务查询服务的单元测试：失败任务列表（failed 开关/状态/商家/时间/关键词）、详情、存在性校验。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① `failed` 缺省归一为 true（record 紧凑构造器）且 true 时追加 `status IN (2,4,5)`；
 * ② 校验顺序 keyword → range → status；③ 时间过滤是 `finished_at` 的**闭区间**（与其它页半开口径不同）；
 * ④ 排序 `updated_at DESC,id DESC`；⑤ `requireTask(null)` 不查库直接 404。
 */
class CouponTaskAdminQueryServiceTest {

    private static final Long TASK_ID = 1L;
    private static final Long MERCHANT_ID = 5L;
    private static final String TASK_NO = "CT1";
    private static final String TITLE = "双十一";
    private static final LocalDateTime UPDATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 2, 23, 59, 59);
    private static final List<Integer> FAILED_STATUSES = List.of(2, 4, 5);

    private CouponTaskMapper taskMapper;
    private CouponTaskAdminViews views;
    private CouponTaskAdminQueryService service;
    private PageResult<CouponTaskAdminViews.AdminCouponTaskView> viewPageResult;
    private CouponTaskAdminViews.AdminCouponTaskDetail detailResult;

    /**
     * list 会构造 LambdaQueryWrapper&lt;CouponTask&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTaskTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CouponTask.class);
    }

    @BeforeEach
    void setUp() {
        taskMapper = mock(CouponTaskMapper.class);
        views = mock(CouponTaskAdminViews.class);
        service = new CouponTaskAdminQueryService(taskMapper, views);
        viewPageResult = new PageResult<>(List.of(), 0L, 1, 20, false);
        detailResult = new CouponTaskAdminViews.AdminCouponTaskDetail(task(5), TASK_NO, null, TASK_NO,
                "老王饭店", "满100减10", 3L, 1L);
        when(views.viewPage(any())).thenReturn(viewPageResult);
        when(views.detail(any())).thenReturn(detailResult);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task(5));
    }

    // -------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 默认失败任务列表：status IN (2,4,5) + updated_at/id 倒序，页交给 viewPage")
    void listFiltersFailedTasksByDefault() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(task(5), task(2))));

        PageResult<CouponTaskAdminViews.AdminCouponTaskView> result = service.list(filter(true, null, null, null),
                pageQuery("1", "20"));

        assertSame(viewPageResult, result, "整页由 viewPage 组装，本类不自行映射");
        verify(views, times(1)).viewPage(any());
        AbstractWrapper<CouponTask, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(where.toUpperCase().contains("STATUS IN"), () -> "失败任务应 IN 过滤：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        for (Integer status : FAILED_STATUSES) {
            assertTrue(params.containsValue(status), () -> "IN 应绑定 " + status + "：" + params);
        }
        assertFalse(hasCondition(where, "status"), () -> "默认不加 status 等值：" + where);
        assertFalse(hasCondition(where, "merchant_id"), () -> "无商家过滤：" + where);
        assertFalse(where.toUpperCase().contains("FINISHED_AT"), () -> "无时间过滤：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词过滤：" + where);
        assertEquals(List.of("UPDATED_AT DESC", "ID DESC"), orderByColumns(where));
    }

    @Test
    @DisplayName("L-2 failed=false 看全部：去掉 status IN，其它条件仍为空")
    void listWithoutFailedFlagDropsStatusIn() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(filter(false, null, null, null), pageQuery("1", "20"));

        AbstractWrapper<CouponTask, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(where.toUpperCase().contains("STATUS IN"), () -> "failed=false 不加 IN：" + where);
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-3 failed 缺省归一：构造传 null 时 record 里是 true，行为同 L-1")
    void listTreatsMissingFailedFlagAsTrue() {
        AdminCouponTaskQuery filter = new AdminCouponTaskQuery(null, null, null, null, null, null);
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        assertTrue(filter.failed(), "缺省必须归一为 true");

        service.list(filter, pageQuery("1", "20"));

        assertTrue(captureListWrapper().getSqlSegment().toUpperCase().contains("STATUS IN"));
    }

    @Test
    @DisplayName("L-4 status 与 IN 叠加：同时有 status IN 与 status = ?(2)")
    void listCombinesFailedInWithStatusEqual() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(filter(true, 2, null, null), pageQuery("1", "20"));

        AbstractWrapper<CouponTask, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(where.toUpperCase().contains("STATUS IN"), () -> "应含 IN：" + where);
        assertTrue(hasCondition(where, "status"), () -> "应含 status 等值：" + where);
        assertEquals(2, conditionValue(wrapper, "status", "="));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, 0, 6, 1})
    @DisplayName("L-5 非法状态：PARAM_ERROR「任务状态不正确」，不查库不组装视图")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "任务状态不正确",
                () -> service.list(filter(true, status, null, null), pageQuery("1", "20")));

        verifyNoInteractions(taskMapper, views);
    }

    @Test
    @DisplayName("L-6 商家过滤：wrapper 含 merchant_id = ?(5)")
    void listFiltersByMerchant() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(filter(true, null, MERCHANT_ID, null), pageQuery("1", "20"));

        assertEquals(MERCHANT_ID, conditionValue(captureListWrapper(), "merchant_id", "="));
    }

    @Test
    @DisplayName("L-7 时间闭区间：finished_at >= from 且 <= to（不是右开）")
    void listUsesClosedFinishedAtRange() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AdminCouponTaskQuery(true, null, null, null, FROM, TO), pageQuery("1", "20"));

        AbstractWrapper<CouponTask, ?, ?> wrapper = captureListWrapper();
        assertEquals(FROM, conditionValue(wrapper, "finished_at", ">="));
        assertEquals(TO, conditionValue(wrapper, "finished_at", "<="));
    }

    @Test
    @DisplayName("L-8 时间范围非法：PARAM_ERROR「时间范围不正确」，不查库")
    void listRejectsInvertedRange() {
        assertBizError(ResultCode.PARAM_ERROR, "时间范围不正确",
                () -> service.list(new AdminCouponTaskQuery(true, null, null, null, TO, FROM),
                        pageQuery("1", "20")));

        verifyNoInteractions(taskMapper, views);
    }

    @Test
    @DisplayName("L-9 关键词 trim + 双列 OR：task_no/title 同括号 OR，参数 %双11%")
    void listFiltersByTrimmedKeyword() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(filter(true, null, null, " 双11 "), pageQuery("1", "20"));

        AbstractWrapper<CouponTask, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasLike(where, "task_no"), () -> "应含 task_no LIKE：" + where);
        assertTrue(hasLike(where, "title"), () -> "应含 title LIKE：" + where);
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(compact.contains("(TASK_NOLIKE") && compact.contains("ORTITLELIKE"),
                () -> "两列应在同一括号内 OR：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.values().stream().filter("%双11%"::equals).count(), () -> "LIKE 参数：" + params);
        assertFalse(params.containsValue(" 双11 "));
    }

    @ParameterizedTest(name = "keyword={0}")
    @MethodSource("blankKeywords")
    @DisplayName("L-10 空白关键词：不加 LIKE，仍只查一次")
    void listSkipsBlankKeyword(String keyword) {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(filter(true, null, null, keyword), pageQuery("1", "20"));

        AbstractWrapper<CouponTask, ?, ?> wrapper = captureListWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("LIKE"),
                () -> "空白关键词不应加 LIKE：" + wrapper.getSqlSegment());
    }

    @Test
    @DisplayName("L-11 关键词超长：PARAM_ERROR「关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "关键词过长",
                () -> service.list(filter(true, null, null, "k".repeat(65)), pageQuery("1", "20")));

        verifyNoInteractions(taskMapper, views);
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("validationOrderCases")
    @DisplayName("L-12 校验顺序：keyword → range → status")
    void listValidatesKeywordThenRangeThenStatus(AdminCouponTaskQuery filter, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.list(filter, pageQuery("1", "20")));

        verifyNoInteractions(taskMapper, views);
    }

    @Test
    @DisplayName("L-13 空页：返回空 PageResult（total=0、hasMore=false），viewPage 1 次")
    void listReturnsEmptyPage() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<CouponTaskAdminViews.AdminCouponTaskView> result =
                service.list(filter(true, null, null, null), pageQuery("1", "20"));

        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        assertTrue(result.records().isEmpty());
        verify(views, times(1)).viewPage(any());
    }

    @Test
    @DisplayName("L-14 分页钳制：PageQuery(0,1000) 传出 Page 为 1/100")
    void listClampsPaging() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        service.list(filter(true, null, null, null), pageQuery("0", "1000"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(taskMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-14b query 为 null：NPE（query.toPage），不查库")
    void listFailsOnNullQuery() {
        assertThrows(NullPointerException.class,
                () -> service.list(filter(true, null, null, null), null));

        verify(taskMapper, never()).selectPage(any(), any());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-14c filter 为 null：NPE（filter.keyword），不查库")
    void listFailsOnNullFilter() {
        assertThrows(NullPointerException.class, () -> service.list(null, pageQuery("1", "20")));

        verify(taskMapper, never()).selectPage(any(), any());
    }

    // ------------------------------------------------------- detail/requireTask

    @Test
    @DisplayName("D-1 详情正常：先 requireTask 再委托 views.detail(task)")
    void detailDelegatesToViews() {
        CouponTask task = task(5);

        assertSame(detailResult, service.detail(TASK_ID));

        verify(taskMapper, times(1)).selectById(TASK_ID);
        verify(views, times(1)).detail(task);
    }

    @Test
    @DisplayName("D-2 详情任务不存在：404「发券任务不存在」，不组装视图")
    void detailRejectsMissingTask() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在", () -> service.detail(TASK_ID));

        verify(views, never()).detail(any());
    }

    @Test
    @DisplayName("D-3 详情 taskId 为 null：404 且不查库")
    void detailRejectsNullTaskId() {
        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在", () -> service.detail(null));

        verifyNoInteractions(taskMapper, views);
    }

    @Test
    @DisplayName("D-4 requireTask 正常：返回同一实体")
    void requireTaskReturnsEntity() {
        CouponTask task = task(5);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);

        assertSame(task, service.requireTask(TASK_ID));
        verify(taskMapper, times(1)).selectById(TASK_ID);
    }

    @Test
    @DisplayName("D-5 requireTask id 为 null：404 且不查库")
    void requireTaskRejectsNullId() {
        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在", () -> service.requireTask(null));

        verifyNoInteractions(taskMapper);
    }

    @Test
    @DisplayName("D-6 requireTask 不存在：404「发券任务不存在」")
    void requireTaskRejectsMissingTask() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "发券任务不存在", () -> service.requireTask(TASK_ID));
    }

    @Test
    @DisplayName("D-7 requireTask 不校验状态/归属：成功任务、别家商家也照常返回")
    void requireTaskIgnoresStatusAndOwnership() {
        CouponTask task = task(3);
        task.setMerchantId(99L);
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);

        assertSame(task, service.requireTask(TASK_ID));
    }

    @Test
    @DisplayName("D-8 Views 异常传播：原样抛出，不包装")
    void detailPropagatesViewsFailure() {
        IllegalStateException failure = new IllegalStateException("x");
        when(views.detail(any())).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.detail(TASK_ID));

        assertSame(failure, thrown);
    }

    // ------------------------------------------------------------ 协作/契约

    @Test
    @DisplayName("V-1 列表不自行映射：返回对象与 viewPage 结果是同一引用")
    void listReturnsViewPageResultAsIs() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(task(5))));

        assertSame(viewPageResult, service.list(filter(true, null, null, null), pageQuery("1", "20")));
    }

    @Test
    @DisplayName("V-2 viewPage 收到原始 Page：current/size/total/records 未被改写")
    void viewPageReceivesRawPage() {
        CouponTask task = task(5);
        Page<CouponTask> raw = page(2, 10, 35, List.of(task));
        when(taskMapper.selectPage(any(), any())).thenReturn(raw);

        service.list(filter(true, null, null, null), pageQuery("2", "10"));

        ArgumentCaptor<Page<CouponTask>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(views, times(1)).viewPage(pageCaptor.capture());
        Page<CouponTask> passed = pageCaptor.getValue();
        assertEquals(2L, passed.getCurrent());
        assertEquals(10L, passed.getSize());
        assertEquals(35L, passed.getTotal());
        assertSame(task, passed.getRecords().get(0));
    }

    @Test
    @DisplayName("V-3 只读：只调用 selectPage/selectById，绝不写库")
    void serviceIsReadOnly() {
        when(taskMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(filter(true, null, null, null), pageQuery("1", "20"));
        service.detail(TASK_ID);

        verify(taskMapper, times(1)).selectPage(any(), any());
        verify(taskMapper, times(1)).selectById(TASK_ID);
        verify(taskMapper, never()).insert(any(CouponTask.class));
        verify(taskMapper, never()).update(any(), any());
        verify(taskMapper, never()).delete(any());
        verifyNoMoreInteractions(taskMapper);
    }

    @Test
    @DisplayName("V-4 requireTask 为公共契约：detail 与直接调用的 404 语义一致")
    void detailSharesRequireTaskContract() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(null);

        BizException viaDetail = assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.detail(TASK_ID));
        BizException viaRequire = assertBizError(ResultCode.NOT_FOUND, "发券任务不存在",
                () -> service.requireTask(TASK_ID));

        assertEquals(viaRequire.getCode(), viaDetail.getCode());
        assertEquals(viaRequire.getMessage(), viaDetail.getMessage());
        verify(views, never()).detail(any());
    }

    @ParameterizedTest(name = "failed={0}")
    @MethodSource("failedFlagCases")
    @DisplayName("V-5 AdminCouponTaskQuery 归一：null→true、false→false、true→true")
    void queryNormalizesFailedFlag(Boolean input, boolean expected) {
        assertEquals(expected, new AdminCouponTaskQuery(input, null, null, null, null, null).failed());
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<CouponTask, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<CouponTask>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(taskMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<CouponTask, ?, ?>) wrapperCaptor.getValue();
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

    private static boolean hasLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\s+(?:\\?|#\\{)",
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

    private static AdminCouponTaskQuery filter(Boolean failed, Integer status, Long merchantId, String keyword) {
        return new AdminCouponTaskQuery(failed, status, merchantId, keyword, null, null);
    }

    private static CouponTask task(Integer status) {
        CouponTask task = new CouponTask();
        task.setId(TASK_ID);
        task.setTaskNo(TASK_NO);
        task.setMerchantId(MERCHANT_ID);
        task.setTemplateId(7L);
        task.setTitle(TITLE);
        task.setStatus(status);
        task.setUpdatedAt(UPDATED_AT);
        return task;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<CouponTask> page(long current, long size, long total, List<CouponTask> records) {
        Page<CouponTask> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> blankKeywords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("   "));
    }

    private static Stream<Arguments> validationOrderCases() {
        return Stream.of(
                Arguments.of(new AdminCouponTaskQuery(true, 3, null, "k".repeat(65), TO, FROM), "关键词过长"),
                Arguments.of(new AdminCouponTaskQuery(true, 3, null, null, TO, FROM), "时间范围不正确"));
    }

    private static Stream<Arguments> failedFlagCases() {
        return Stream.of(
                Arguments.of((Boolean) null, true),
                Arguments.of(false, false),
                Arguments.of(true, true));
    }
}
