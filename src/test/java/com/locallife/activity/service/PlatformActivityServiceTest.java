package com.locallife.activity.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.activity.entity.PlatformActivity;
import com.locallife.activity.mapper.PlatformActivityMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.RecordComponent;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 平台活动位服务的单元测试：管理端分页/新建/部分更新/改状态，以及 C 端「上线且在时间窗内」列表。
 * <p>
 * 本类只依赖 {@link PlatformActivityMapper}，不启 Spring、不连库。按规格 30 条测试矩阵锁定：
 * 异常码与文案原文、必填/长度/数值/时间窗边界、落库字段归一化、UPDATE 的 SET 与 WHERE 绑定值、
 * PATCH 的 null=不改与空串=清空、状态白名单（无迁移图）以及 C 端窗口的左闭右开语义。
 */
class PlatformActivityServiceTest {

    private static final long ID = 1L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime START_AT = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime END_AT = LocalDateTime.of(2026, 12, 31, 0, 0);

    private PlatformActivityMapper activityMapper;
    private PlatformActivityService service;

    /**
     * list/update/updateStatus/listOnline 都会解析 PlatformActivity 的 lambda 列名，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initPlatformActivityTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PlatformActivity.class);
    }

    @BeforeEach
    void setUp() {
        activityMapper = mock(PlatformActivityMapper.class);
        service = new PlatformActivityService(activityMapper);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页：无 status/LIKE 条件、sort_no DESC,id DESC、records 保留实体原对象")
    void listReturnsAllActivities() {
        PlatformActivity first = activity(2L, "活动A", 1);
        PlatformActivity second = activity(3L, "活动B", 0);
        Page<PlatformActivity> page = new Page<>(1, 20);
        page.setTotal(100);
        page.setRecords(List.of(first, second));
        when(activityMapper.selectPage(any(), any())).thenReturn(page);

        PageResult<PlatformActivity> result = service.list(null, null, pageQuery("1", "20"));

        assertEquals(100L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertTrue(result.hasMore());
        assertEquals(2, result.records().size());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
        assertEquals(Integer.valueOf(1), result.records().get(0).getStatus());
        assertEquals(Integer.valueOf(7), result.records().get(0).getSortNo());
        assertEquals(CREATED_AT, result.records().get(0).getCreatedAt());

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).selectPage(pageCaptor.capture(), wrapperCaptor.capture());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(20L, pageCaptor.getValue().getSize());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        assertEquals(List.of("SORT_NO DESC", "ID DESC"), orderByColumns(where));
        assertFalse(hasExactCondition(where, "status"), () -> "未筛选时不应出现 status 条件：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词时不应出现 LIKE：" + where);
        assertTrue(paramsOf(wrapper).isEmpty(),
                () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-2 status=2 + 关键词去空白：status 绑定 2，title LIKE %春节%")
    void listFiltersByStatusAndTrimmedKeyword() {
        when(activityMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<PlatformActivity> result = service.list(2, " 春节 ", pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());

        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(hasExactCondition(where, "status"), () -> "应含 status 条件：" + where);
        assertTrue(hasLike(where, "title"), () -> "应含 title LIKE：" + where);
        assertEquals(2, params.size(), () -> "只应绑定 status 与关键词：" + params);
        assertTrue(params.containsValue(2), () -> "status 应绑定 2：" + params);
        assertTrue(params.containsValue("%春节%"), () -> "LIKE 参数应为去空白后的 %春节%：" + params);
        assertFalse(params.containsValue(" 春节 "), "不得把未 trim 的关键词直接下发");
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("L-3 非法 status：PARAM_ERROR「活动状态不正确」，不查库")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "活动状态不正确",
                () -> service.list(status, null, pageQuery("1", "20")));

        verifyNoInteractions(activityMapper);
    }

    @Test
    @DisplayName("L-4 关键词超过 64：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list(null, "k".repeat(65), pageQuery("1", "20")));

        verifyNoInteractions(activityMapper);
    }

    @Test
    @DisplayName("L-4b 关键词正好 64：放行并原样包 % 下发")
    void listAcceptsKeywordAtLimit() {
        when(activityMapper.selectPage(any(), any())).thenReturn(emptyPage());

        service.list(null, "k".repeat(64), pageQuery("1", "20"));

        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        Map<String, Object> params = paramsOf(detailOf(wrapperCaptor.getValue()));
        assertEquals(1, params.size());
        assertTrue(params.containsValue("%" + "k".repeat(64) + "%"), () -> "关键词应原样下发：" + params);
    }

    @Test
    @DisplayName("L-5 空结果：records=[]、total=0、hasMore=false，分页钳制为 1/20")
    void listReturnsEmptyPage() {
        when(activityMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<PlatformActivity> result = service.list(null, null, pageQuery("0", "0"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(activityMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(20L, pageCaptor.getValue().getSize());
    }

    @Test
    @DisplayName("L-5b size 上限：PageQuery(size=999) 只按 100 查询")
    void listClampsPageSizeToHundred() {
        when(activityMapper.selectPage(any(), any())).thenReturn(emptyPage());

        service.list(null, null, pageQuery("2", "999"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(activityMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(2L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("C-1 最小创建：title trim、type 大写、sortNo/status 缺省 0、其余 null，回读返回")
    void createAppliesDefaultsAndNormalizesType() {
        stubInsertWithId(10L);
        PlatformActivity saved = activity(10L, "春节活动", 0);
        when(activityMapper.selectById(10L)).thenReturn(saved);

        PlatformActivity created = service.create(createRequest(" 春节活动 ", null, null, null,
                "banner", null, null, null, null));

        assertSame(saved, created);
        ArgumentCaptor<PlatformActivity> insertCaptor = ArgumentCaptor.forClass(PlatformActivity.class);
        verify(activityMapper, times(1)).insert(insertCaptor.capture());
        PlatformActivity inserted = insertCaptor.getValue();
        assertEquals("春节活动", inserted.getTitle());
        assertEquals("BANNER", inserted.getType());
        assertEquals(Integer.valueOf(0), inserted.getSortNo());
        assertEquals(Integer.valueOf(0), inserted.getStatus());
        assertNull(inserted.getSubtitle());
        assertNull(inserted.getImageUrl());
        assertNull(inserted.getLinkUrl());
        assertNull(inserted.getStartAt());
        assertNull(inserted.getEndAt());
        verify(activityMapper, times(1)).selectById(10L);
    }

    @ParameterizedTest(name = "title={0}")
    @MethodSource("invalidTitles")
    @DisplayName("C-2 标题非法：PARAM_ERROR「活动标题长度为 1-64 个字符」，不 insert")
    void createRejectsInvalidTitle(String title) {
        assertBizError(ResultCode.PARAM_ERROR, "活动标题长度为 1-64 个字符",
                () -> service.create(createRequest(title, null, null, null, "BANNER", null, null, null, null)));

        verifyNoInteractions(activityMapper);
    }

    @ParameterizedTest(name = "type={0}")
    @MethodSource("invalidCreateTypes")
    @DisplayName("C-3 类型非法：PARAM_ERROR「活动类型只能是 BANNER 或 ACTIVITY」，不 insert")
    void createRejectsInvalidType(String type) {
        assertBizError(ResultCode.PARAM_ERROR, "活动类型只能是 BANNER 或 ACTIVITY",
                () -> service.create(createRequest("春节活动", null, null, null, type, null, null, null, null)));

        verifyNoInteractions(activityMapper);
    }

    @ParameterizedTest(name = "sortNo={0}")
    @MethodSource("sortNoCases")
    @DisplayName("C-4 排序值边界：0/9999 落库同值；-1/10000 报「排序值必须在 0-9999 之间」")
    void createAppliesSortNoBoundary(Integer sortNo, String expectedError) {
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError,
                    () -> service.create(createRequest("春节活动", null, null, null, "BANNER",
                            sortNo, null, null, null)));

            verifyNoInteractions(activityMapper);
            return;
        }

        stubInsertWithId(10L);
        when(activityMapper.selectById(10L)).thenReturn(activity(10L, "春节活动", 0));

        service.create(createRequest("春节活动", null, null, null, "BANNER", sortNo, null, null, null));

        ArgumentCaptor<PlatformActivity> insertCaptor = ArgumentCaptor.forClass(PlatformActivity.class);
        verify(activityMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(sortNo, insertCaptor.getValue().getSortNo());
    }

    @ParameterizedTest(name = "status={0}")
    @MethodSource("createStatusCases")
    @DisplayName("C-5 状态：null 落库 0、0/1/2 落同值、3/-1 报「活动状态不正确」")
    void createAppliesStatusDefaultAndWhitelist(Integer status, String expectedError) {
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError,
                    () -> service.create(createRequest("春节活动", null, null, null, "BANNER",
                            null, status, null, null)));

            verifyNoInteractions(activityMapper);
            return;
        }

        stubInsertWithId(10L);
        when(activityMapper.selectById(10L)).thenReturn(activity(10L, "春节活动", 0));

        service.create(createRequest("春节活动", null, null, null, "BANNER", null, status, null, null));

        ArgumentCaptor<PlatformActivity> insertCaptor = ArgumentCaptor.forClass(PlatformActivity.class);
        verify(activityMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(status == null ? Integer.valueOf(0) : status, insertCaptor.getValue().getStatus());
    }

    @ParameterizedTest(name = "subtitle={0},imageUrl={1},linkUrl={2}")
    @MethodSource("overlongOptionalTexts")
    @DisplayName("C-6 可选文本超长：subtitle 129 / imageUrl 256 / linkUrl 256 分别报 PARAM_ERROR")
    void createRejectsOverlongOptionalTexts(String subtitle, String imageUrl, String linkUrl, String expectedError) {
        assertBizError(ResultCode.PARAM_ERROR, expectedError,
                () -> service.create(createRequest("春节活动", subtitle, imageUrl, linkUrl,
                        "BANNER", null, null, null, null)));

        verifyNoInteractions(activityMapper);
    }

    @Test
    @DisplayName("C-6b 可选文本全为空白：一律落库 null")
    void createBlanksOptionalTextsToNull() {
        stubInsertWithId(10L);
        when(activityMapper.selectById(10L)).thenReturn(activity(10L, "春节活动", 0));

        service.create(createRequest("春节活动", "  ", "  ", "  ", "BANNER", null, null, null, null));

        ArgumentCaptor<PlatformActivity> insertCaptor = ArgumentCaptor.forClass(PlatformActivity.class);
        verify(activityMapper, times(1)).insert(insertCaptor.capture());
        PlatformActivity inserted = insertCaptor.getValue();
        assertNull(inserted.getSubtitle());
        assertNull(inserted.getImageUrl());
        assertNull(inserted.getLinkUrl());
    }

    @Test
    @DisplayName("C-6c 可选文本正好到端点：subtitle 128 / imageUrl 255 / linkUrl 255 原样落库")
    void createAcceptsOptionalTextAtLimit() {
        stubInsertWithId(10L);
        when(activityMapper.selectById(10L)).thenReturn(activity(10L, "春节活动", 0));
        String subtitle = "s".repeat(128);
        String url = "u".repeat(255);

        service.create(createRequest("春节活动", " " + subtitle + " ", url, url, "BANNER", null, null, null, null));

        ArgumentCaptor<PlatformActivity> insertCaptor = ArgumentCaptor.forClass(PlatformActivity.class);
        verify(activityMapper, times(1)).insert(insertCaptor.capture());
        PlatformActivity inserted = insertCaptor.getValue();
        assertEquals(128, inserted.getSubtitle().length());
        assertEquals(subtitle, inserted.getSubtitle());
        assertEquals(255, inserted.getImageUrl().length());
        assertEquals(255, inserted.getLinkUrl().length());
    }

    @ParameterizedTest(name = "startAt={0}, endAt={1}")
    @MethodSource("windowAndFormatCases")
    @DisplayName("C-7 时间窗与格式：区间校验、空格与 ISO 解析、空串落 null、带偏移解析失败")
    void createValidatesWindowAndFormat(String startAt, String endAt, String expectedError,
                                        LocalDateTime expectedStart, LocalDateTime expectedEnd) {
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError,
                    () -> service.create(createRequest("春节活动", null, null, null, "BANNER",
                            null, null, startAt, endAt)));

            verifyNoInteractions(activityMapper);
            return;
        }

        stubInsertWithId(10L);
        when(activityMapper.selectById(10L)).thenReturn(activity(10L, "春节活动", 0));

        service.create(createRequest("春节活动", null, null, null, "BANNER", null, null, startAt, endAt));

        ArgumentCaptor<PlatformActivity> insertCaptor = ArgumentCaptor.forClass(PlatformActivity.class);
        verify(activityMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(expectedStart, insertCaptor.getValue().getStartAt());
        assertEquals(expectedEnd, insertCaptor.getValue().getEndAt());
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("U-1 只改标题：SET 只含 title，WHERE id=1，回读两次")
    void updateOnlyChangesTitle() {
        PlatformActivity current = activity(ID, "旧名", 0);
        PlatformActivity updated = activity(ID, "新名", 0);
        when(activityMapper.selectById(ID)).thenReturn(current, updated);
        when(activityMapper.update(isNull(), any())).thenReturn(1);

        PlatformActivity result = service.update(ID,
                updateRequest(" 新名 ", null, null, null, null, null, null, null, null));

        assertSame(updated, result);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String set = wrapper.getSqlSet();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(set, "title"), () -> "SET 应写 title：" + set);
        for (String column : List.of("subtitle", "image_url", "link_url", "type", "sort_no",
                "status", "start_at", "end_at")) {
            assertFalse(hasExactCondition(set, column), () -> "未提交的字段不得出现在 SET：" + column + " set=" + set);
        }
        assertTrue(hasExactCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "只应绑定 id 与 title：" + params);
        assertTrue(params.containsValue("新名"), () -> "SET title 应写 trim 后的新名：" + params);
        assertTrue(params.containsValue(ID), () -> "WHERE id 应绑定 1：" + params);
        verify(activityMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("U-2 多字段 + 空串清空：SET 含 8 列，清空字段绑定 null，type 归一化为 ACTIVITY")
    void updateClearsTextsAndAppliesOperationFields() {
        PlatformActivity current = activity(ID, "旧名", 0);
        PlatformActivity updated = activity(ID, "旧名", 1);
        updated.setStatus(1);
        when(activityMapper.selectById(ID)).thenReturn(current, updated);
        when(activityMapper.update(isNull(), any())).thenReturn(1);

        PlatformActivity result = service.update(ID,
                updateRequest(null, "", "", "", "activity", 5, 1, "", ""));

        assertSame(updated, result);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String set = wrapper.getSqlSet();
        for (String column : List.of("subtitle", "image_url", "link_url", "start_at", "end_at",
                "type", "sort_no", "status")) {
            assertTrue(hasExactCondition(set, column), () -> "SET 应含 " + column + "：" + set);
        }
        assertFalse(hasExactCondition(set, "title"), () -> "title 未提交不应写：" + set);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(9, params.size(), () -> "8 个 SET + 1 个 WHERE id：" + params);
        assertEquals(5, params.values().stream().filter(Objects::isNull).count(),
                () -> "subtitle/image_url/link_url/start_at/end_at 应绑定 null 表示清空：" + params);
        assertTrue(params.containsValue("ACTIVITY"), () -> "type 应归一化为 ACTIVITY：" + params);
        assertTrue(params.containsValue(5), () -> "sort_no 应绑定 5：" + params);
        assertTrue(params.containsValue(1), () -> "status 应绑定 1：" + params);
        assertTrue(params.containsValue(ID), () -> "WHERE id 应绑定 1：" + params);
        verify(activityMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("U-3 只改结束时间与现有开始时间冲突：PARAM_ERROR「开始时间不能晚于结束时间」，不 update")
    void updateRejectsWindowConflictWithExistingStart() {
        PlatformActivity current = activity(ID, "活动", 0);
        current.setStartAt(LocalDateTime.of(2026, 12, 10, 0, 0));
        when(activityMapper.selectById(ID)).thenReturn(current);

        assertBizError(ResultCode.PARAM_ERROR, "开始时间不能晚于结束时间",
                () -> service.update(ID,
                        updateRequest(null, null, null, null, null, null, null, null, "2026-12-09 00:00:00")));

        verify(activityMapper, never()).update(any(), any());
        verify(activityMapper, times(1)).selectById(ID);
    }

    @Test
    @DisplayName("U-4 空 PATCH：PARAM_ERROR「没有需要修改的内容」，查一次不 update")
    void updateRejectsEmptyPatch() {
        when(activityMapper.selectById(ID)).thenReturn(activity(ID, "活动", 0));

        assertBizError(ResultCode.PARAM_ERROR, "没有需要修改的内容",
                () -> service.update(ID,
                        updateRequest(null, null, null, null, null, null, null, null, null)));

        verify(activityMapper, times(1)).selectById(ID);
        verify(activityMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "id={0}")
    @MethodSource("missingActivityIds")
    @DisplayName("U-5 目标不存在 / id 为 null：NOT_FOUND「活动不存在」，不 update")
    void updateRejectsMissingTarget(Long id) {
        assertBizError(ResultCode.NOT_FOUND, "活动不存在",
                () -> service.update(id,
                        updateRequest("新名", null, null, null, null, null, null, null, null)));

        verify(activityMapper, never()).update(any(), any());
        if (id == null) {
            verifyNoInteractions(activityMapper);
        } else {
            verify(activityMapper, times(1)).selectById(ID);
        }
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("invalidUpdateRequests")
    @DisplayName("U-6 字段校验失败：PARAM_ERROR 对应文案，不 update")
    void updateRejectsInvalidFields(PlatformActivityService.UpdateRequest request, String expectedMessage) {
        when(activityMapper.selectById(ID)).thenReturn(activity(ID, "活动", 0));

        assertBizError(ResultCode.PARAM_ERROR, expectedMessage, () -> service.update(ID, request));

        verify(activityMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-7 时间格式错误优先于字段校验：报开始时间格式文案，不 update")
    void updateFailsTimeFormatBeforeTitleValidation() {
        when(activityMapper.selectById(ID)).thenReturn(activity(ID, "活动", 0));

        assertBizError(ResultCode.PARAM_ERROR, "开始时间格式不正确，应为 yyyy-MM-dd HH:mm:ss 或 ISO 格式",
                () -> service.update(ID,
                        updateRequest("", null, null, null, null, null, null, "x", null)));

        verify(activityMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("staleUpdateCases")
    @DisplayName("U-8 影响 0 行：返回回读的 fresh 行；回读被并发删除则 NOT_FOUND「活动不存在」")
    void updateResolvesStaleRow(PlatformActivity fresh, String expectedMessage) {
        PlatformActivity current = activity(ID, "旧名", 0);
        when(activityMapper.selectById(ID)).thenReturn(current).thenReturn(fresh);
        when(activityMapper.update(isNull(), any())).thenReturn(0);

        PlatformActivityService.UpdateRequest request =
                updateRequest("新名", null, null, null, null, null, null, null, null);
        if (expectedMessage == null) {
            assertSame(fresh, service.update(ID, request));
        } else {
            assertBizError(ResultCode.NOT_FOUND, expectedMessage, () -> service.update(ID, request));
        }

        verify(activityMapper, times(1)).update(isNull(), any());
        verify(activityMapper, times(2)).selectById(ID);
    }

    // ------------------------------------------------------------ updateStatus

    @Test
    @DisplayName("S-1 草稿→上线：SET status=1，WHERE id=1，回读两次")
    void updateStatusPublishesDraft() {
        PlatformActivity current = activity(ID, "活动", 0);
        PlatformActivity updated = activity(ID, "活动", 1);
        when(activityMapper.selectById(ID)).thenReturn(current, updated);
        when(activityMapper.update(isNull(), any())).thenReturn(1);

        PlatformActivity result = service.updateStatus(ID, 1);

        assertSame(updated, result);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String set = wrapper.getSqlSet();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(set, "status"), () -> "SET 应写 status：" + set);
        assertTrue(hasExactCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertFalse(hasExactCondition(where, "status"), () -> "status 只应出现在 SET：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "只应绑定 id 与 status：" + params);
        assertTrue(params.containsValue(1), () -> "SET status 应绑定 1：" + params);
        assertTrue(params.containsValue(ID), () -> "WHERE id 应绑定 1：" + params);
        verify(activityMapper, times(2)).selectById(ID);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {1, 2, 0})
    @DisplayName("S-2 任意目标状态：无迁移约束，SET 同值并回读")
    void updateStatusAcceptsAnyTargetStatus(int status) {
        PlatformActivity current = activity(ID, "活动", 1);
        PlatformActivity updated = activity(ID, "活动", status);
        when(activityMapper.selectById(ID)).thenReturn(current, updated);
        when(activityMapper.update(isNull(), any())).thenReturn(1);

        PlatformActivity result = service.updateStatus(ID, status);

        assertSame(updated, result);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(hasExactCondition(wrapper.getSqlSet(), "status"));
        assertTrue(paramsOf(wrapper).containsValue(status),
                () -> "SET status 应绑定 " + status + "：" + paramsOf(wrapper));
        verify(activityMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("S-2b 同值重复：status 1→1 仍发一次 UPDATE，无幂等短路")
    void updateStatusRepeatsSameValue() {
        PlatformActivity current = activity(ID, "活动", 1);
        PlatformActivity updated = activity(ID, "活动", 1);
        when(activityMapper.selectById(ID)).thenReturn(current, updated);
        when(activityMapper.update(isNull(), any())).thenReturn(1);

        PlatformActivity result = service.updateStatus(ID, 1);

        assertSame(updated, result);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(hasExactCondition(wrapper.getSqlSet(), "status"),
                () -> "同值也必须发 SET status：" + wrapper.getSqlSet());
        verify(activityMapper, times(2)).selectById(ID);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("S-3 非法状态：PARAM_ERROR「活动状态不正确」，先校验后查库")
    void updateStatusRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "活动状态不正确", () -> service.updateStatus(ID, status));

        verifyNoInteractions(activityMapper);
    }

    @Test
    @DisplayName("S-4a 目标不存在：NOT_FOUND「活动不存在」，不 update")
    void updateStatusRejectsMissingTarget() {
        when(activityMapper.selectById(ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "活动不存在", () -> service.updateStatus(ID, 1));

        verify(activityMapper, never()).update(any(), any());
        verify(activityMapper, times(1)).selectById(ID);
    }

    @Test
    @DisplayName("S-4b id 为 null：NOT_FOUND「活动不存在」，不查库不 update")
    void updateStatusRejectsNullId() {
        assertBizError(ResultCode.NOT_FOUND, "活动不存在", () -> service.updateStatus(null, 1));

        verifyNoInteractions(activityMapper);
    }

    @Test
    @DisplayName("S-5 更新后回读被并发删除：NOT_FOUND「活动不存在」，update 已执行")
    void updateStatusFailsWhenReadBackDeleted() {
        when(activityMapper.selectById(ID)).thenReturn(activity(ID, "活动", 0)).thenReturn(null);
        when(activityMapper.update(isNull(), any())).thenReturn(1);

        assertBizError(ResultCode.NOT_FOUND, "活动不存在", () -> service.updateStatus(ID, 1));

        verify(activityMapper, times(1)).update(isNull(), any());
        verify(activityMapper, times(2)).selectById(ID);
    }

    // -------------------------------------------------------------- listOnline

    @Test
    @DisplayName("O-1 C 端无类型筛选：status=1、窗口左闭右开、sort_no DESC,id DESC，仅 8 个字段")
    void listOnlineReturnsPublishedActivities() {
        PlatformActivity first = activity(2L, "活动A", 1);
        PlatformActivity second = activity(3L, "活动B", 1);
        when(activityMapper.selectList(any())).thenReturn(List.of(first, second));

        List<PlatformActivityService.PublicActivityRow> rows = service.listOnline(null);

        assertEquals(2, rows.size());
        assertEquals(Long.valueOf(2L), rows.get(0).id());
        assertEquals("活动A", rows.get(0).title());
        assertEquals("副标题", rows.get(0).subtitle());
        assertEquals("https://img.example.com/a.png", rows.get(0).imageUrl());
        assertEquals("https://locallife.example.com/a", rows.get(0).linkUrl());
        assertEquals("BANNER", rows.get(0).type());
        assertEquals(START_AT, rows.get(0).startAt());
        assertEquals(END_AT, rows.get(0).endAt());
        assertEquals(Long.valueOf(3L), rows.get(1).id());
        assertEquals("活动B", rows.get(1).title());
        assertEquals(List.of("id", "title", "subtitle", "imageUrl", "linkUrl", "type", "startAt", "endAt"),
                Arrays.stream(PlatformActivityService.PublicActivityRow.class.getRecordComponents())
                        .map(RecordComponent::getName)
                        .toList());

        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(hasExactCondition(where, "status"), () -> "应只查 status=1：" + where);
        assertTrue(paramsOf(wrapper).containsValue(1),
                () -> "status 应绑定 1：" + paramsOf(wrapper));
        assertTrue(compact.contains("(START_ATISNULLORSTART_AT<="),
                () -> "开始时间应为 (start_at IS NULL OR start_at <= ?)：" + where);
        assertTrue(compact.contains("(END_ATISNULLOREND_AT>"),
                () -> "结束时间应为 (end_at IS NULL OR end_at > ?)：" + where);
        assertEquals(List.of("SORT_NO DESC", "ID DESC"), orderByColumns(where));
        assertEquals(3, paramsOf(wrapper).size(),
                () -> "只应绑定 status 与同一个 now 两次：" + paramsOf(wrapper));
    }

    @ParameterizedTest(name = "type={0}")
    @MethodSource("onlineTypeCases")
    @DisplayName("O-2 类型归一化与空串：「 banner 」按 BANNER 过滤；空串/空白不加类型条件")
    void listOnlineNormalizesType(String type, boolean expectTypeCondition) {
        when(activityMapper.selectList(any())).thenReturn(List.of());

        service.listOnline(type);

        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = paramsOf(wrapper);
        if (expectTypeCondition) {
            assertTrue(hasExactCondition(where, "type"), () -> "应含 type 条件：" + where);
            assertTrue(params.containsValue("BANNER"), () -> "type 应归一化为 BANNER：" + params);
            assertEquals(4, params.size(), () -> "status+type+两个 now：" + params);
        } else {
            assertFalse(hasExactCondition(where, "type"), () -> "空白类型不应加条件：" + where);
            assertFalse(params.containsValue("BANNER"), () -> "空白类型不应绑定值：" + params);
            assertEquals(3, params.size(), () -> "status+两个 now：" + params);
        }
    }

    @Test
    @DisplayName("O-3 非法类型：PARAM_ERROR「活动类型只能是 BANNER 或 ACTIVITY」，不查库")
    void listOnlineRejectsInvalidType() {
        assertBizError(ResultCode.PARAM_ERROR, "活动类型只能是 BANNER 或 ACTIVITY",
                () -> service.listOnline("COUPON"));

        verifyNoInteractions(activityMapper);
    }

    @Test
    @DisplayName("O-4 空结果：返回空 List，且因 toList() 不可变，add 抛 UnsupportedOperationException")
    void listOnlineReturnsImmutableEmptyList() {
        when(activityMapper.selectList(any())).thenReturn(List.of());

        List<PlatformActivityService.PublicActivityRow> rows = service.listOnline(null);

        assertTrue(rows.isEmpty());
        assertEquals(0, rows.size());
        assertThrows(UnsupportedOperationException.class,
                () -> rows.add(new PlatformActivityService.PublicActivityRow(1L, "活动", null, null, null,
                        "BANNER", null, null)));
        verify(activityMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("O-5 时间窗取时一次：两端绑定同一个 now，start_at<=now 且 end_at>now")
    void listOnlineUsesSingleNowForWindow() {
        when(activityMapper.selectList(any())).thenReturn(List.of());
        LocalDateTime before = LocalDateTime.now().minusSeconds(1);

        service.listOnline(null);

        LocalDateTime after = LocalDateTime.now().plusSeconds(1);
        ArgumentCaptor<Wrapper<PlatformActivity>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(activityMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<PlatformActivity, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = paramsOf(wrapper);
        List<LocalDateTime> boundTimes = params.values().stream()
                .filter(LocalDateTime.class::isInstance)
                .map(LocalDateTime.class::cast)
                .toList();
        assertEquals(2, boundTimes.size(), () -> "两个时间条件应各绑一个 now：" + params);
        assertEquals(boundTimes.get(0), boundTimes.get(1), "两端必须共用同一次 now()");
        assertFalse(boundTimes.get(0).isBefore(before), "now 应取自方法调用期间");
        assertFalse(boundTimes.get(0).isAfter(after), "now 应取自方法调用期间");
        assertTrue(hasComparison(where, "start_at", "<="), () -> "开始时间应为 <=：" + where);
        assertTrue(hasComparison(where, "end_at", ">"), () -> "结束时间应为 >：" + where);
        assertFalse(hasComparison(where, "end_at", ">="), () -> "结束时间不得为 >=（右开）：" + where);
    }

    @Test
    @DisplayName("O-5b selectList 返回 null：stream() 抛 NPE")
    void listOnlineFailsWhenSelectListReturnsNull() {
        when(activityMapper.selectList(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.listOnline(null));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<PlatformActivity, ?, ?> detailOf(Wrapper<PlatformActivity> wrapper) {
        return (AbstractWrapper<PlatformActivity, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq/like/le/gt）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<PlatformActivity, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    /**
     * 精确匹配「某列 = 占位符」，用负向后顾避免被 {@code parent_id} 之类的子串误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 精确匹配「某列 LIKE 占位符」，占位符只认 {@code ?} 或 {@code #{...}}，不用 {@code \S+} 以免吞掉运算符。
     */
    private static boolean hasLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\s+(?:\\?|#\\{)",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 精确匹配「某列 比较符 占位符」，比较符按字面量匹配，避免 {@code >} 误命中 {@code >=}。
     */
    private static boolean hasComparison(String where, String column, String operator) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*" + Pattern.quote(operator)
                        + "\\s*(?:\\?|#\\{)", Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 解析 ORDER BY 子句为「列 方向」列表，保证排序列与顺序完全一致，避免被子串误命中。
     */
    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "列表查询必须带 ORDER BY：" + where);
        return Arrays.stream(where.substring(orderByIndex + "ORDER BY".length()).split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private void stubInsertWithId(long id) {
        when(activityMapper.insert(any(PlatformActivity.class))).thenAnswer(invocation -> {
            PlatformActivity entity = invocation.getArgument(0);
            entity.setId(id);
            return 1;
        });
    }

    private static PlatformActivityService.CreateRequest createRequest(String title, String subtitle, String imageUrl,
                                                                       String linkUrl, String type, Integer sortNo,
                                                                       Integer status, String startAt, String endAt) {
        return new PlatformActivityService.CreateRequest(title, subtitle, imageUrl, linkUrl, type, sortNo, status,
                startAt, endAt);
    }

    private static PlatformActivityService.UpdateRequest updateRequest(String title, String subtitle, String imageUrl,
                                                                       String linkUrl, String type, Integer sortNo,
                                                                       Integer status, String startAt, String endAt) {
        return new PlatformActivityService.UpdateRequest(title, subtitle, imageUrl, linkUrl, type, sortNo, status,
                startAt, endAt);
    }

    private static PlatformActivity activity(long id, String title, Integer status) {
        PlatformActivity activity = new PlatformActivity();
        activity.setId(id);
        activity.setTitle(title);
        activity.setSubtitle("副标题");
        activity.setImageUrl("https://img.example.com/a.png");
        activity.setLinkUrl("https://locallife.example.com/a");
        activity.setType(PlatformActivity.TYPE_BANNER);
        activity.setSortNo(7);
        activity.setStatus(status);
        activity.setStartAt(START_AT);
        activity.setEndAt(END_AT);
        activity.setCreatedAt(CREATED_AT);
        activity.setUpdatedAt(CREATED_AT.plusHours(1));
        return activity;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<PlatformActivity> emptyPage() {
        Page<PlatformActivity> page = new Page<>(1, 20);
        page.setTotal(0);
        page.setRecords(List.of());
        return page;
    }

    private static Stream<Arguments> invalidTitles() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(" "),
                Arguments.of("t".repeat(65)));
    }

    private static Stream<Arguments> invalidCreateTypes() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("OTHER"),
                Arguments.of("券活动"));
    }

    private static Stream<Arguments> sortNoCases() {
        return Stream.of(
                Arguments.of(0, null),
                Arguments.of(9999, null),
                Arguments.of(-1, "排序值必须在 0-9999 之间"),
                Arguments.of(10000, "排序值必须在 0-9999 之间"));
    }

    private static Stream<Arguments> createStatusCases() {
        return Stream.of(
                Arguments.of((Integer) null, null),
                Arguments.of(0, null),
                Arguments.of(1, null),
                Arguments.of(2, null),
                Arguments.of(3, "活动状态不正确"),
                Arguments.of(-1, "活动状态不正确"));
    }

    private static Stream<Arguments> overlongOptionalTexts() {
        return Stream.of(
                Arguments.of("s".repeat(129), null, null, "活动副标题不能超过 128 个字符"),
                Arguments.of(null, "u".repeat(256), null, "图片地址不能超过 255 个字符"),
                Arguments.of(null, null, "u".repeat(256), "跳转地址不能超过 255 个字符"));
    }

    private static Stream<Arguments> windowAndFormatCases() {
        LocalDateTime newYearEve = LocalDateTime.of(2026, 12, 10, 0, 0);
        return Stream.of(
                Arguments.of("2026-12-10 00:00:00", "2026-12-09 00:00:00", "开始时间不能晚于结束时间", null, null),
                Arguments.of("2026-12-10 00:00:00", "2026-12-10 00:00:00", null, newYearEve, newYearEve),
                Arguments.of("2026/12/10", null,
                        "开始时间格式不正确，应为 yyyy-MM-dd HH:mm:ss 或 ISO 格式", null, null),
                Arguments.of(null, "abc",
                        "结束时间格式不正确，应为 yyyy-MM-dd HH:mm:ss 或 ISO 格式", null, null),
                Arguments.of("", null, null, null, null),
                Arguments.of("2026-12-10T08:30", null, null, LocalDateTime.of(2026, 12, 10, 8, 30), null),
                Arguments.of("2026-12-10T08:30+08:00", null,
                        "开始时间格式不正确，应为 yyyy-MM-dd HH:mm:ss 或 ISO 格式", null, null));
    }

    private static Stream<Arguments> missingActivityIds() {
        return Stream.of(
                Arguments.of(ID),
                Arguments.of((Long) null));
    }

    private static Stream<Arguments> invalidUpdateRequests() {
        return Stream.of(
                Arguments.of(updateRequest("", null, null, null, null, null, null, null, null),
                        "活动标题长度为 1-64 个字符"),
                Arguments.of(updateRequest("t".repeat(65), null, null, null, null, null, null, null, null),
                        "活动标题长度为 1-64 个字符"),
                Arguments.of(updateRequest(null, null, null, null, "", null, null, null, null),
                        "活动类型只能是 BANNER 或 ACTIVITY"),
                Arguments.of(updateRequest(null, null, null, null, null, -1, null, null, null),
                        "排序值必须在 0-9999 之间"),
                Arguments.of(updateRequest(null, null, null, null, null, null, 3, null, null),
                        "活动状态不正确"),
                Arguments.of(updateRequest(null, "s".repeat(129), null, null, null, null, null, null, null),
                        "活动副标题不能超过 128 个字符"),
                Arguments.of(updateRequest(null, null, "u".repeat(256), null, null, null, null, null, null),
                        "图片地址不能超过 255 个字符"),
                Arguments.of(updateRequest(null, null, null, "u".repeat(256), null, null, null, null, null),
                        "跳转地址不能超过 255 个字符"));
    }

    private static Stream<Arguments> staleUpdateCases() {
        return Stream.of(
                Arguments.of(activity(ID, "新名", 0), null),
                Arguments.of((PlatformActivity) null, "活动不存在"));
    }

    private static Stream<Arguments> onlineTypeCases() {
        return Stream.of(
                Arguments.of(" banner ", true),
                Arguments.of("", false),
                Arguments.of("   ", false));
    }
}
