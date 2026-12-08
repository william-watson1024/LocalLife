package com.locallife.announcement.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.announcement.entity.PlatformAnnouncement;
import com.locallife.announcement.mapper.PlatformAnnouncementMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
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

import java.lang.reflect.RecordComponent;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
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
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 平台公告服务的单元测试：管理端分页/新建/部分编辑/改状态，以及 C 端 latest 的 limit 钳制与字段裁剪。
 * <p>
 * 本类此前零覆盖，矩阵按「title→content→status 的校验顺序」「title/content 传空串是报错而非清空」
 * 「published_at 只在进入 1 且此前非 1 时写入」「latest 用 LIMIT 钳制 1-20」逐条锁定；
 * update/updateStatus 的 SET 用「列 → 绑定值」解析断言，不依赖列顺序。
 */
class PlatformAnnouncementServiceTest {

    private static final Long ID = 1L;
    private static final Long INSERTED_ID = 10L;
    private static final Long CREATED_BY = 900L;
    private static final String TITLE = "停服公告";
    private static final String CONTENT = "内容";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime PUBLISHED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private static final Pattern SET_PATTERN = Pattern.compile("(?<![\\w])([a-z_]+)=#\\{[^}]*?\\.(\\w+)}");

    private PlatformAnnouncementMapper announcementMapper;
    private PlatformAnnouncementService service;

    /**
     * list/update/updateStatus/latest 都会解析 PlatformAnnouncement 的 lambda 列名，必须先注册表元数据。
     */
    @BeforeAll
    static void initPlatformAnnouncementTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PlatformAnnouncement.class);
    }

    @BeforeEach
    void setUp() {
        announcementMapper = mock(PlatformAnnouncementMapper.class);
        service = new PlatformAnnouncementService(announcementMapper);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页：无 status/LIKE 条件、id 倒序，records 为实体原对象")
    void listReturnsAllAnnouncements() {
        PlatformAnnouncement first = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT);
        PlatformAnnouncement second = announcement(2L, "维护公告", PlatformAnnouncement.STATUS_DRAFT, null);
        when(announcementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 35, List.of(first, second)));

        PageResult<PlatformAnnouncement> result = service.list(null, null, pageQuery("1", "20"));

        assertEquals(35L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertTrue(result.hasMore());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
        assertEquals(CONTENT, result.records().get(0).getContent());
        assertEquals(CREATED_BY, result.records().get(0).getCreatedBy());

        AbstractWrapper<PlatformAnnouncement, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(hasCondition(where, "status"), () -> "无筛选时不应出现 status 条件：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词时不应出现 LIKE：" + where);
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-2 status=2 + 关键词去空白：status 绑 2、title LIKE %公告%")
    void listFiltersByStatusAndTrimmedKeyword() {
        when(announcementMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<PlatformAnnouncement> result = service.list(2, " 公告 ", pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<PlatformAnnouncement, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "status"), () -> "应含 status：" + where);
        assertTrue(hasLike(where, "title"), () -> "应含 title LIKE：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "status 与关键词：" + params);
        assertTrue(params.containsValue(2), () -> "status 应绑定 2：" + params);
        assertTrue(params.containsValue("%公告%"), () -> "LIKE 参数应为 trim 后包 %：" + params);
        assertFalse(params.containsValue(" 公告 "));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("L-3 非法 status：PARAM_ERROR「公告状态不正确」，不查库")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "公告状态不正确",
                () -> service.list(status, null, pageQuery("1", "20")));

        verifyNoInteractions(announcementMapper);
    }

    @Test
    @DisplayName("L-4 关键词超长：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list(null, "k".repeat(65), pageQuery("1", "20")));

        verifyNoInteractions(announcementMapper);
    }

    @Test
    @DisplayName("L-5 空页与分页钳制：records=[]、hasMore=false、传出 Page 为 1/100")
    void listReturnsEmptyPageWithClampedPaging() {
        when(announcementMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        PageResult<PlatformAnnouncement> result = service.list(null, null, pageQuery("0", "1000"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(announcementMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("L-5b query 为 null：NPE（query.toPage），不查库")
    void listFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.list(null, null, null));

        verify(announcementMapper, never()).selectPage(any(), any());
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("C-1 正常草稿创建：title/content trim、status=0、publishedAt 为 null，返回回读行")
    void createPersistsDraft() {
        stubInsertWithId();
        PlatformAnnouncement saved = announcement(INSERTED_ID, TITLE, PlatformAnnouncement.STATUS_DRAFT, null);
        when(announcementMapper.selectById(INSERTED_ID)).thenReturn(saved);

        PlatformAnnouncement created = service.create(
                new PlatformAnnouncementService.CreateRequest(" 停服公告 ", " 内容 ", null), CREATED_BY);

        assertSame(saved, created);
        ArgumentCaptor<PlatformAnnouncement> insertCaptor = ArgumentCaptor.forClass(PlatformAnnouncement.class);
        verify(announcementMapper, times(1)).insert(insertCaptor.capture());
        PlatformAnnouncement inserted = insertCaptor.getValue();
        assertEquals(TITLE, inserted.getTitle());
        assertEquals(CONTENT, inserted.getContent());
        assertEquals(Integer.valueOf(PlatformAnnouncement.STATUS_DRAFT), inserted.getStatus());
        assertEquals(CREATED_BY, inserted.getCreatedBy());
        assertNull(inserted.getPublishedAt(), "草稿不应有发布时间");
        verify(announcementMapper, times(1)).selectById(INSERTED_ID);
    }

    @Test
    @DisplayName("C-2 直接发布创建：status=1 时 publishedAt 取调用时刻")
    void createPublishedAnnouncementStampsPublishTime() {
        stubInsertWithId();
        when(announcementMapper.selectById(INSERTED_ID))
                .thenReturn(announcement(INSERTED_ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT));

        LocalDateTime before = LocalDateTime.now();
        service.create(new PlatformAnnouncementService.CreateRequest(TITLE, CONTENT,
                PlatformAnnouncement.STATUS_PUBLISHED), CREATED_BY);
        LocalDateTime after = LocalDateTime.now();

        ArgumentCaptor<PlatformAnnouncement> insertCaptor = ArgumentCaptor.forClass(PlatformAnnouncement.class);
        verify(announcementMapper, times(1)).insert(insertCaptor.capture());
        LocalDateTime publishedAt = insertCaptor.getValue().getPublishedAt();
        assertTrue(publishedAt != null, "已发布必须有 publishedAt");
        assertFalse(publishedAt.isBefore(before), () -> "publishedAt 应取调用时刻：" + publishedAt);
        assertFalse(publishedAt.isAfter(after), () -> "publishedAt 应取调用时刻：" + publishedAt);
        assertEquals(Integer.valueOf(PlatformAnnouncement.STATUS_PUBLISHED), insertCaptor.getValue().getStatus());
    }

    @ParameterizedTest(name = "title={0}")
    @MethodSource("invalidTitles")
    @DisplayName("C-3 标题非法：PARAM_ERROR「公告标题长度为 1-128 个字符」，不 insert")
    void createRejectsInvalidTitle(String title) {
        assertBizError(ResultCode.PARAM_ERROR, "公告标题长度为 1-128 个字符",
                () -> service.create(new PlatformAnnouncementService.CreateRequest(title, CONTENT, null),
                        CREATED_BY));

        verifyNoInteractions(announcementMapper);
    }

    @ParameterizedTest(name = "content={0}")
    @MethodSource("blankContents")
    @DisplayName("C-4 内容空白：PARAM_ERROR「请输入公告内容」，不 insert")
    void createRejectsBlankContent(String content) {
        assertBizError(ResultCode.PARAM_ERROR, "请输入公告内容",
                () -> service.create(new PlatformAnnouncementService.CreateRequest(TITLE, content, null),
                        CREATED_BY));

        verifyNoInteractions(announcementMapper);
    }

    @ParameterizedTest(name = "length={0}")
    @MethodSource("contentLengthCases")
    @DisplayName("C-5 内容长度：trim 后 5000 放行、5001 报「公告内容不能超过 5000 个字符」")
    void createValidatesContentLength(String content, String expectedError) {
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError,
                    () -> service.create(new PlatformAnnouncementService.CreateRequest(TITLE, content, null),
                            CREATED_BY));

            verifyNoInteractions(announcementMapper);
            return;
        }

        stubInsertWithId();
        when(announcementMapper.selectById(INSERTED_ID))
                .thenReturn(announcement(INSERTED_ID, TITLE, PlatformAnnouncement.STATUS_DRAFT, null));

        service.create(new PlatformAnnouncementService.CreateRequest(TITLE, content, null), CREATED_BY);

        ArgumentCaptor<PlatformAnnouncement> insertCaptor = ArgumentCaptor.forClass(PlatformAnnouncement.class);
        verify(announcementMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(5000, insertCaptor.getValue().getContent().length());
        assertEquals("c".repeat(5000), insertCaptor.getValue().getContent());
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("C-6 状态非法：PARAM_ERROR「公告状态不正确」，不 insert")
    void createRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "公告状态不正确",
                () -> service.create(new PlatformAnnouncementService.CreateRequest(TITLE, CONTENT, status),
                        CREATED_BY));

        verifyNoInteractions(announcementMapper);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("createValidationOrderCases")
    @DisplayName("C-7 校验顺序：title → content → status，先命中先抛")
    void createValidatesInOrder(String title, String content, Integer status, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.create(new PlatformAnnouncementService.CreateRequest(title, content, status),
                        CREATED_BY));

        verifyNoInteractions(announcementMapper);
    }

    @Test
    @DisplayName("C-8 插入后回读为 null：方法返回 null，不抛 404")
    void createReturnsNullWhenReadBackMissing() {
        stubInsertWithId();
        when(announcementMapper.selectById(INSERTED_ID)).thenReturn(null);

        PlatformAnnouncement created = service.create(
                new PlatformAnnouncementService.CreateRequest(TITLE, CONTENT, null), CREATED_BY);

        assertNull(created);
        verify(announcementMapper, times(1)).insert(any(PlatformAnnouncement.class));
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("U-1 只改标题：SET 仅 title（trim 后），WHERE id=1")
    void updateOnlyChangesTitle() {
        PlatformAnnouncement current = announcement(ID, "旧", PlatformAnnouncement.STATUS_DRAFT, null);
        PlatformAnnouncement updated = announcement(ID, "新", PlatformAnnouncement.STATUS_DRAFT, null);
        when(announcementMapper.selectById(ID)).thenReturn(current, updated);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        PlatformAnnouncement result = service.update(ID,
                new PlatformAnnouncementService.UpdateRequest(" 新 ", null, null));

        assertSame(updated, result);
        AbstractWrapper<PlatformAnnouncement, ?, ?> wrapper = captureUpdateWrapper();
        Map<String, Object> values = setValues(wrapper);
        assertEquals(Map.of("title", "新"), values);
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertTrue(paramsOf(wrapper).containsValue(ID));
        verify(announcementMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("U-2 只改内容：SET 仅 content（trim 后），不写 published_at")
    void updateOnlyChangesContent() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        service.update(ID, new PlatformAnnouncementService.UpdateRequest(null, " 新内容 ", null));

        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(Map.of("content", "新内容"), values);
    }

    @Test
    @DisplayName("U-3 空 PATCH：PARAM_ERROR「没有需要修改的内容」，不 update")
    void updateRejectsEmptyPatch() {
        when(announcementMapper.selectById(ID))
                .thenReturn(announcement(ID, TITLE, PlatformAnnouncement.STATUS_DRAFT, null));

        assertBizError(ResultCode.PARAM_ERROR, "没有需要修改的内容",
                () -> service.update(ID, new PlatformAnnouncementService.UpdateRequest(null, null, null)));

        verify(announcementMapper, times(1)).selectById(ID);
        verify(announcementMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "id={0}")
    @MethodSource("missingAnnouncementIds")
    @DisplayName("U-4 目标不存在/id 为 null：NOT_FOUND「公告不存在」，不 update")
    void updateRejectsMissingAnnouncement(Long id) {
        if (id != null) {
            when(announcementMapper.selectById(id)).thenReturn(null);
        }

        assertBizError(ResultCode.NOT_FOUND, "公告不存在",
                () -> service.update(id, new PlatformAnnouncementService.UpdateRequest("新", null, null)));

        verify(announcementMapper, never()).update(any(), any());
        if (id == null) {
            verifyNoInteractions(announcementMapper);
        }
    }

    @Test
    @DisplayName("U-5 首次发布（0→1）：SET status=1 且 published_at 取 now")
    void updateStampsPublishTimeOnFirstPublish() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_DRAFT, null);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        LocalDateTime before = LocalDateTime.now();
        service.update(ID, new PlatformAnnouncementService.UpdateRequest(null, null,
                PlatformAnnouncement.STATUS_PUBLISHED));
        LocalDateTime after = LocalDateTime.now();

        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(1, values.get("status"));
        assertTrue(values.get("published_at") instanceof LocalDateTime,
                () -> "首次发布必须写 published_at：" + values);
        LocalDateTime publishedAt = (LocalDateTime) values.get("published_at");
        assertFalse(publishedAt.isBefore(before));
        assertFalse(publishedAt.isAfter(after));
    }

    @Test
    @DisplayName("U-6 重复发布保留首次时间：SET 只有 status，不含 published_at")
    void updateKeepsFirstPublishTime() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        service.update(ID, new PlatformAnnouncementService.UpdateRequest(null, null,
                PlatformAnnouncement.STATUS_PUBLISHED));

        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(Map.of("status", 1), values);
        assertEquals(PUBLISHED_AT, current.getPublishedAt(), "回读值仍是首次发布时间");
    }

    @Test
    @DisplayName("U-7 已发布但缺发布时间：SET status + published_at（历史数据补时间）")
    void updateStampsMissingPublishTime() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, null);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        service.update(ID, new PlatformAnnouncementService.UpdateRequest(null, null,
                PlatformAnnouncement.STATUS_PUBLISHED));

        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(1, values.get("status"));
        assertTrue(values.get("published_at") instanceof LocalDateTime, () -> "缺时间必须补：" + values);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("invalidUpdateRequests")
    @DisplayName("U-8 字段非法：title/content/status 各自报错且不 update；空串不能清空")
    void updateRejectsInvalidFields(PlatformAnnouncementService.UpdateRequest request, String expectedMessage) {
        when(announcementMapper.selectById(ID))
                .thenReturn(announcement(ID, TITLE, PlatformAnnouncement.STATUS_DRAFT, null));

        assertBizError(ResultCode.PARAM_ERROR, expectedMessage, () -> service.update(ID, request));

        verify(announcementMapper, never()).update(any(), any());
    }

    // ----------------------------------------------------------- updateStatus

    @Test
    @DisplayName("S-1 单独发布（0→1）：SET status=1 + published_at，回读 2 次")
    void updateStatusPublishesDraft() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_DRAFT, null);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        LocalDateTime before = LocalDateTime.now();
        PlatformAnnouncement result = service.updateStatus(ID, PlatformAnnouncement.STATUS_PUBLISHED);
        LocalDateTime after = LocalDateTime.now();

        assertSame(current, result);
        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(1, values.get("status"));
        assertTrue(values.get("published_at") instanceof LocalDateTime, () -> "发布必须写时间：" + values);
        LocalDateTime publishedAt = (LocalDateTime) values.get("published_at");
        assertFalse(publishedAt.isBefore(before));
        assertFalse(publishedAt.isAfter(after));
        verify(announcementMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("S-2 重复发布幂等：SET 只有 status，published_at 不被改写")
    void updateStatusRepeatPublishKeepsTime() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        service.updateStatus(ID, PlatformAnnouncement.STATUS_PUBLISHED);

        assertEquals(Map.of("status", 1), setValues(captureUpdateWrapper()));
    }

    @Test
    @DisplayName("S-3 下线不清发布时间：SET 只有 status=2")
    void updateStatusOfflineKeepsPublishTime() {
        PlatformAnnouncement current = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT);
        when(announcementMapper.selectById(ID)).thenReturn(current, current);
        when(announcementMapper.update(isNull(), any())).thenReturn(1);

        service.updateStatus(ID, PlatformAnnouncement.STATUS_OFFLINE);

        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertEquals(Map.of("status", 2), values);
        assertFalse(values.containsKey("published_at"), "下线不得清空 published_at");
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("invalidUpdateStatusCases")
    @DisplayName("S-4 非法状态（先校验）与目标不存在：400/404 各自命中")
    void updateStatusRejectsInvalidStatusOrMissingTarget(long id, int status, ResultCode code, String message) {
        assertBizError(code, message, () -> service.updateStatus(id, status));

        if (code == ResultCode.PARAM_ERROR) {
            verifyNoInteractions(announcementMapper);
        } else {
            verify(announcementMapper, times(1)).selectById(id);
            verify(announcementMapper, never()).update(any(), any());
        }
    }

    // ----------------------------------------------------------------- latest

    @Test
    @DisplayName("T-1 默认 limit=5：status=1、published_at/id 倒序、LIMIT 5，行只有 4 个字段")
    void latestReturnsPublishedRows() {
        PlatformAnnouncement first = announcement(ID, TITLE, PlatformAnnouncement.STATUS_PUBLISHED, PUBLISHED_AT);
        PlatformAnnouncement second = announcement(2L, "维护公告", PlatformAnnouncement.STATUS_PUBLISHED,
                PUBLISHED_AT.minusDays(1));
        when(announcementMapper.selectList(any())).thenReturn(List.of(first, second));

        List<PlatformAnnouncementService.PublicAnnouncementRow> rows = service.latest(null);

        assertEquals(List.of(
                new PlatformAnnouncementService.PublicAnnouncementRow(ID, TITLE, CONTENT, PUBLISHED_AT),
                new PlatformAnnouncementService.PublicAnnouncementRow(2L, "维护公告", CONTENT,
                        PUBLISHED_AT.minusDays(1))), rows);
        assertEquals(List.of("id", "title", "content", "publishedAt"),
                Arrays.stream(PlatformAnnouncementService.PublicAnnouncementRow.class.getRecordComponents())
                        .map(RecordComponent::getName)
                        .toList());
        AbstractWrapper<PlatformAnnouncement, ?, ?> wrapper = captureLatestWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "status"), () -> "C 端只查已发布：" + where);
        assertTrue(paramsOf(wrapper).containsValue(1), () -> "status 应绑定 1：" + paramsOf(wrapper));
        assertEquals(List.of("PUBLISHED_AT DESC", "ID DESC"), orderByColumns(where));
        assertTrue(where.trim().toUpperCase().endsWith("LIMIT 5"), () -> "默认 LIMIT 5：" + where);
    }

    @ParameterizedTest(name = "limit={0}")
    @MethodSource("limitCases")
    @DisplayName("T-2 limit 钳制：<1→1、>20→20、其余原样")
    void latestClampsLimit(Integer limit, int expectedLimit) {
        when(announcementMapper.selectList(any())).thenReturn(List.of());

        service.latest(limit);

        String where = captureLatestWrapper().getSqlSegment();
        assertTrue(where.trim().toUpperCase().endsWith("LIMIT " + expectedLimit),
                () -> "limit=" + limit + " 应钳制为 LIMIT " + expectedLimit + "：" + where);
    }

    @Test
    @DisplayName("T-3 空结果：返回空不可变列表，add 抛 UnsupportedOperationException")
    void latestReturnsImmutableEmptyList() {
        when(announcementMapper.selectList(any())).thenReturn(List.of());

        List<PlatformAnnouncementService.PublicAnnouncementRow> rows = service.latest(3);

        assertTrue(rows.isEmpty());
        assertEquals(0, rows.size());
        assertThrows(UnsupportedOperationException.class,
                () -> rows.add(new PlatformAnnouncementService.PublicAnnouncementRow(ID, TITLE, CONTENT,
                        PUBLISHED_AT)));
    }

    @Test
    @DisplayName("T-4 selectList 返回 null：.stream() 抛 NPE")
    void latestFailsWhenSelectListReturnsNull() {
        when(announcementMapper.selectList(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.latest(null));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<PlatformAnnouncement, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<PlatformAnnouncement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(announcementMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<PlatformAnnouncement, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<PlatformAnnouncement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(announcementMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<PlatformAnnouncement, ?, ?> captureLatestWrapper() {
        ArgumentCaptor<Wrapper<PlatformAnnouncement>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(announcementMapper, times(1)).selectList(wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<PlatformAnnouncement, ?, ?> detailOf(Wrapper<PlatformAnnouncement> wrapper) {
        return (AbstractWrapper<PlatformAnnouncement, ?, ?>) wrapper;
    }

    /**
     * 把 {@code SET col=#{...MPGENVALn}} 解析成 列名 → 绑定值，避免依赖列的顺序。
     */
    private static Map<String, Object> setValues(AbstractWrapper<PlatformAnnouncement, ?, ?> wrapper) {
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        Matcher matcher = SET_PATTERN.matcher(wrapper.getSqlSet());
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        assertFalse(values.isEmpty(), () -> "未能解析 SET 子句：" + wrapper.getSqlSet());
        return values;
    }

    /**
     * 取 Wrapper 的绑定参数（含 WHERE）：MP 的条件参数在生成 SQL 片段时才写入，先触发生成。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<PlatformAnnouncement, ?, ?> wrapper) {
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

    private void stubInsertWithId() {
        when(announcementMapper.insert(any(PlatformAnnouncement.class))).thenAnswer(invocation -> {
            PlatformAnnouncement announcement = invocation.getArgument(0);
            announcement.setId(INSERTED_ID);
            return 1;
        });
    }

    private static PlatformAnnouncement announcement(long id, String title, Integer status,
                                                     LocalDateTime publishedAt) {
        PlatformAnnouncement announcement = new PlatformAnnouncement();
        announcement.setId(id);
        announcement.setTitle(title);
        announcement.setContent(CONTENT);
        announcement.setStatus(status);
        announcement.setPublishedAt(publishedAt);
        announcement.setCreatedBy(CREATED_BY);
        announcement.setCreatedAt(CREATED_AT);
        announcement.setUpdatedAt(CREATED_AT);
        return announcement;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<PlatformAnnouncement> page(long current, long size, long total,
                                                   List<PlatformAnnouncement> records) {
        Page<PlatformAnnouncement> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> invalidTitles() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("  "),
                Arguments.of("t".repeat(129)));
    }

    private static Stream<Arguments> blankContents() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("  "));
    }

    private static Stream<Arguments> contentLengthCases() {
        return Stream.of(
                Arguments.of("c".repeat(5000), null),
                Arguments.of("c".repeat(5001), "公告内容不能超过 5000 个字符"),
                Arguments.of(" " + "c".repeat(5000) + " ", null));
    }

    private static Stream<Arguments> createValidationOrderCases() {
        return Stream.of(
                Arguments.of("", "", 3, "公告标题长度为 1-128 个字符"),
                Arguments.of(TITLE, "", 3, "请输入公告内容"));
    }

    private static Stream<Arguments> invalidUpdateRequests() {
        return Stream.of(
                Arguments.of(new PlatformAnnouncementService.UpdateRequest("", null, null),
                        "公告标题长度为 1-128 个字符"),
                Arguments.of(new PlatformAnnouncementService.UpdateRequest(null, "", null),
                        "请输入公告内容"),
                Arguments.of(new PlatformAnnouncementService.UpdateRequest(null, null, 3),
                        "公告状态不正确"),
                Arguments.of(new PlatformAnnouncementService.UpdateRequest("", "", null),
                        "公告标题长度为 1-128 个字符"));
    }

    private static Stream<Arguments> missingAnnouncementIds() {
        return Stream.of(
                Arguments.of((Long) null),
                Arguments.of(ID));
    }

    private static Stream<Arguments> invalidUpdateStatusCases() {
        return Stream.of(
                Arguments.of(ID, 3, ResultCode.PARAM_ERROR, "公告状态不正确"),
                Arguments.of(ID, -1, ResultCode.PARAM_ERROR, "公告状态不正确"),
                Arguments.of(404L, 2, ResultCode.NOT_FOUND, "公告不存在"));
    }

    private static Stream<Arguments> limitCases() {
        return Stream.of(
                Arguments.of(0, 1),
                Arguments.of(-3, 1),
                Arguments.of(1, 1),
                Arguments.of(20, 20),
                Arguments.of(21, 20),
                Arguments.of(100, 20));
    }
}
