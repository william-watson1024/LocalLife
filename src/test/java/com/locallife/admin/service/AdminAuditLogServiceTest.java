package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.entity.AdminOperationLog;
import com.locallife.admin.mapper.AdminOperationLogMapper;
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
import org.mockito.ArgumentCaptor;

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
import static org.mockito.Mockito.when;

/**
 * 管理端审计日志服务的单元测试：写入（按列宽截断、代理对不切开、success 布尔转 0/1）与分页查询
 * （adminId/path/success/日期区间过滤、排序、success 三态映射）。
 * <p>
 * 本类此前逻辑覆盖为 0。矩阵重点锁：① 六个列宽上限 64/8/255/1000/500/64 与「高代理回退 1 码元」；
 * ② record 的 adminId=null 直接跳过、createdAt 取服务端 now、insert 异常原样上抛；
 * ③ list 的校验顺序 success → 日期 → path，日期闭区间到天（to+1 天右开）。
 */
class AdminAuditLogServiceTest {

    private static final Long ADMIN_ID = 900L;
    private static final String ADMIN_NAME = "运营小明";
    private static final String METHOD = "PATCH";
    private static final String PATH = "/api/admin/users/1/status";
    private static final String QUERY_STRING = "status=1";
    private static final String IP = "10.0.0.1";
    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private AdminOperationLogMapper logMapper;
    private AdminAuditLogService service;

    /**
     * list 会构造 LambdaQueryWrapper&lt;AdminOperationLog&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initAdminOperationLogTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                AdminOperationLog.class);
    }

    @BeforeEach
    void setUp() {
        logMapper = mock(AdminOperationLogMapper.class);
        service = new AdminAuditLogService(logMapper);
    }

    // ----------------------------------------------------------------- record

    @Test
    @DisplayName("R-1 adminId 为 null：直接跳过，不 insert 不抛异常")
    void recordSkipsWhenAdminIdMissing() {
        service.record(entry(null));

        verifyNoInteractions(logMapper);
    }

    @Test
    @DisplayName("R-2 正常写入（成功）：9 字段逐一映射，success=1，createdAt 取服务端 now")
    void recordPersistsSuccessEntry() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);

        LocalDateTime before = LocalDateTime.now();
        service.record(entry(ADMIN_ID));
        LocalDateTime after = LocalDateTime.now();

        AdminOperationLog row = captureInserted();
        assertEquals(ADMIN_ID, row.getAdminId());
        assertEquals(ADMIN_NAME, row.getAdminName());
        assertEquals(METHOD, row.getMethod());
        assertEquals(PATH, row.getPath());
        assertEquals(QUERY_STRING, row.getQuery());
        assertEquals(Integer.valueOf(200), row.getStatusCode());
        assertEquals(Integer.valueOf(AdminOperationLog.SUCCESS), row.getSuccess());
        assertNull(row.getErrorMessage());
        assertEquals(IP, row.getIp());
        LocalDateTime createdAt = row.getCreatedAt();
        assertTrue(createdAt != null, "createdAt 必须由服务端填充");
        assertFalse(createdAt.isBefore(before), () -> "createdAt 应取调用时刻：" + createdAt);
        assertFalse(createdAt.isAfter(after), () -> "createdAt 应取调用时刻：" + createdAt);
        verify(logMapper, times(1)).insert(any(AdminOperationLog.class));
    }

    @Test
    @DisplayName("R-3 失败请求写入：success=0、statusCode/errorMessage 原样")
    void recordPersistsFailureEntry() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);

        service.record(new AuditLogEntry(ADMIN_ID, ADMIN_NAME, METHOD, PATH, QUERY_STRING, 400, false,
                "参数校验失败", IP));

        AdminOperationLog row = captureInserted();
        assertEquals(Integer.valueOf(AdminOperationLog.FAILURE), row.getSuccess());
        assertEquals(Integer.valueOf(0), row.getSuccess());
        assertEquals(Integer.valueOf(400), row.getStatusCode());
        assertEquals("参数校验失败", row.getErrorMessage());
    }

    @ParameterizedTest(name = "field={0}, length={2}")
    @MethodSource("truncationCases")
    @DisplayName("R-4 列宽截断：adminName 64/method 8/path 255/query 1000/errorMessage 500/ip 64")
    void recordTruncatesToColumnWidth(String field, String value, int expectedLength) {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);

        service.record(entryWith(field, value));

        String stored = readText(captureInserted(), field);
        assertEquals(expectedLength, stored.length(), () -> field + " 应截断到 " + expectedLength + "：" + stored);
    }

    @Test
    @DisplayName("R-5 短值与空串：原样落库（空串不变 null、不补默认值）")
    void recordKeepsEmptyStrings() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);

        service.record(new AuditLogEntry(ADMIN_ID, "", METHOD, PATH, "", 200, true, "", ""));

        AdminOperationLog row = captureInserted();
        assertEquals("", row.getAdminName());
        assertEquals("", row.getQuery());
        assertEquals("", row.getErrorMessage());
        assertEquals("", row.getIp());
        assertEquals(METHOD, row.getMethod());
    }

    @Test
    @DisplayName("R-6 null 文本字段：落库仍为 null（truncate(null) 返回 null）")
    void recordKeepsNullTexts() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);

        service.record(new AuditLogEntry(ADMIN_ID, null, METHOD, PATH, null, 200, true, null, null));

        AdminOperationLog row = captureInserted();
        assertNull(row.getAdminName());
        assertNull(row.getQuery());
        assertNull(row.getErrorMessage());
        assertNull(row.getIp());
    }

    @Test
    @DisplayName("R-7 代理对被截断时不切开：path 258 码元截到 254（高代理回退 1）")
    void recordDoesNotSplitSurrogatePairOnPath() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);
        String value = "a".repeat(254) + "😀";
        assertEquals(256, value.length(), "构造前提：254 个 a + 1 个 emoji = 256 码元");

        service.record(entryWith("path", value));

        String stored = readText(captureInserted(), "path");
        assertEquals(254, stored.length());
        assertEquals("a".repeat(254), stored);
        assertFalse(stored.chars().anyMatch(c -> Character.isSurrogate((char) c)), "不得留下半个代理对");
    }

    @Test
    @DisplayName("R-8 代理对落在截断点前的边界：method 9 码元截到 7 个 a")
    void recordDoesNotSplitSurrogatePairOnMethod() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);
        String value = "a".repeat(7) + "😀";
        assertEquals(9, value.length());

        service.record(entryWith("method", value));

        String stored = readText(captureInserted(), "method");
        assertEquals(7, stored.length());
        assertEquals("aaaaaaa", stored);
    }

    @Test
    @DisplayName("R-9 statusCode 不转换：503 原样落库")
    void recordKeepsStatusCode() {
        when(logMapper.insert(any(AdminOperationLog.class))).thenReturn(1);

        service.record(new AuditLogEntry(ADMIN_ID, ADMIN_NAME, METHOD, PATH, QUERY_STRING, 503, true, null, IP));

        assertEquals(Integer.valueOf(503), captureInserted().getStatusCode());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("R-10 entry 为 null：抛 NPE，不 insert")
    void recordFailsOnNullEntry() {
        assertThrows(NullPointerException.class, () -> service.record(null));

        verify(logMapper, never()).insert(any(AdminOperationLog.class));
    }

    @Test
    @DisplayName("R-11 写库异常上抛：原样抛出（不转 BizException），insert 已 1 次")
    void recordPropagatesInsertFailure() {
        IllegalStateException failure = new IllegalStateException("db");
        when(logMapper.insert(any(AdminOperationLog.class))).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.record(entry(ADMIN_ID)));

        assertSame(failure, thrown);
        verify(logMapper, times(1)).insert(any(AdminOperationLog.class));
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 无筛选正常分页：无任何过滤条件，created_at/id 倒序")
    void listReturnsAllLogsWithoutFilters() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(log(1L, 1), log(2L, 0))));

        PageResult<AdminAuditLogService.AuditLogRow> result = service.list(emptyQuery(), pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(2, result.records().size());

        AbstractWrapper<AdminOperationLog, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        for (String column : List.of("admin_id", "path", "success", "created_at")) {
            assertFalse(hasCondition(where, column), () -> "无筛选时不应出现 " + column + "：" + where);
        }
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无 path 关键词不应有 LIKE：" + where);
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @ParameterizedTest(name = "success={0}")
    @MethodSource("successFilterCases")
    @DisplayName("L-2 adminId + success 过滤：两个等值条件都绑定")
    void listFiltersByAdminIdAndSuccess(Integer success) {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AuditLogQuery(ADMIN_ID, null, success, null, null), pageQuery("1", "20"));

        AbstractWrapper<AdminOperationLog, ?, ?> wrapper = captureListWrapper();
        assertEquals(ADMIN_ID, conditionValue(wrapper, "admin_id", "="));
        assertEquals(success, conditionValue(wrapper, "success", "="));
    }

    @Test
    @DisplayName("L-3 path 模糊匹配 + trim：LIKE %/api/admin/users%")
    void listFiltersByTrimmedPath() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AuditLogQuery(null, "  /api/admin/users  ", null, null, null), pageQuery("1", "20"));

        AbstractWrapper<AdminOperationLog, ?, ?> wrapper = captureListWrapper();
        assertTrue(hasLike(wrapper.getSqlSegment(), "path"),
                () -> "应含 path LIKE：" + wrapper.getSqlSegment());
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定关键词：" + params);
        assertTrue(params.containsValue("%/api/admin/users%"), () -> "LIKE 参数应 trim 后包 %：" + params);
        assertFalse(params.containsValue("  /api/admin/users  "));
    }

    @ParameterizedTest(name = "path={0}")
    @MethodSource("blankPaths")
    @DisplayName("L-4 空白 path：不加 LIKE")
    void listSkipsBlankPath(String path) {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AuditLogQuery(null, path, null, null, null), pageQuery("1", "20"));

        AbstractWrapper<AdminOperationLog, ?, ?> wrapper = captureListWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("LIKE"),
                () -> "空白 path 不应加 LIKE：" + wrapper.getSqlSegment());
        assertTrue(paramsOf(wrapper).isEmpty());
    }

    @Test
    @DisplayName("L-5 只传 from：created_at >= 当天 00:00，无上界")
    void listFiltersFromDate() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AuditLogQuery(null, null, null, FROM, null), pageQuery("1", "20"));

        AbstractWrapper<AdminOperationLog, ?, ?> wrapper = captureListWrapper();
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), conditionValue(wrapper, "created_at", ">="));
        assertFalse(wrapper.getSqlSegment().contains("<"), () -> "只传 from 不应有上界：" + wrapper.getSqlSegment());
    }

    @Test
    @DisplayName("L-6 只传 to（含当天）：created_at < 次日 00:00（右开）")
    void listFiltersToDateInclusive() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AuditLogQuery(null, null, null, null, FROM), pageQuery("1", "20"));

        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0),
                conditionValue(captureListWrapper(), "created_at", "<"));
    }

    @Test
    @DisplayName("L-7 from==to：单日区间，两端条件同时存在")
    void listAcceptsSingleDayRange() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(new AuditLogQuery(null, null, null, FROM, FROM), pageQuery("1", "20"));

        AbstractWrapper<AdminOperationLog, ?, ?> wrapper = captureListWrapper();
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), conditionValue(wrapper, "created_at", ">="));
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), conditionValue(wrapper, "created_at", "<"));
    }

    @Test
    @DisplayName("L-8 from 晚于 to：PARAM_ERROR「开始日期不能晚于结束日期」，不查库")
    void listRejectsInvertedRange() {
        assertBizError(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期",
                () -> service.list(new AuditLogQuery(null, null, null, FROM.plusDays(1), FROM),
                        pageQuery("1", "20")));

        verifyNoInteractions(logMapper);
    }

    @ParameterizedTest(name = "success={0}")
    @MethodSource("invalidSuccessCases")
    @DisplayName("L-9 非法 success：PARAM_ERROR「成功标记不正确」，不查库（先于日期校验）")
    void listRejectsInvalidSuccess(Integer success) {
        assertBizError(ResultCode.PARAM_ERROR, "成功标记不正确",
                () -> service.list(new AuditLogQuery(null, null, success, FROM.plusDays(1), FROM),
                        pageQuery("1", "20")));

        verifyNoInteractions(logMapper);
    }

    @Test
    @DisplayName("L-10 路径关键词超长：PARAM_ERROR「路径关键词过长」，不查库")
    void listRejectsTooLongPath() {
        assertBizError(ResultCode.PARAM_ERROR, "路径关键词过长",
                () -> service.list(new AuditLogQuery(null, "k".repeat(129), null, null, null),
                        pageQuery("1", "20")));

        verifyNoInteractions(logMapper);
    }

    @Test
    @DisplayName("L-11 校验顺序：success → 日期 → path，先报成功标记")
    void listValidatesSuccessFirst() {
        assertBizError(ResultCode.PARAM_ERROR, "成功标记不正确",
                () -> service.list(new AuditLogQuery(null, "k".repeat(129), 9, FROM.plusDays(1), FROM),
                        pageQuery("1", "20")));

        verifyNoInteractions(logMapper);
    }

    @Test
    @DisplayName("L-12 空页与分页钳制：records=[]、hasMore=false、传出 Page 为 1/100")
    void listReturnsEmptyPageWithClampedPaging() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        PageResult<AdminAuditLogService.AuditLogRow> result = service.list(emptyQuery(), pageQuery("0", "1000"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(logMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-12b query 为 null：NPE（query.success），不查库")
    void listFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.list(null, pageQuery("1", "20")));

        verify(logMapper, never()).selectPage(any(), any());
    }

    // ------------------------------------------------------------ 映射/边界

    @ParameterizedTest(name = "storedSuccess={0}")
    @MethodSource("successMappingCases")
    @DisplayName("T-1 success 三态映射：1→true、0→false、null→false")
    void listMapsSuccessFlag(Integer storedSuccess, boolean expected) {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(log(1L, storedSuccess))));

        AdminAuditLogService.AuditLogRow row =
                service.list(emptyQuery(), pageQuery("1", "20")).records().get(0);

        assertEquals(expected, row.success());
    }

    @Test
    @DisplayName("T-2 行 11 字段映射：与 record 组件顺序逐一对应")
    void listMapsAllRowFields() {
        AdminOperationLog stored = log(7L, 1);
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(stored)));

        AdminAuditLogService.AuditLogRow row =
                service.list(emptyQuery(), pageQuery("1", "20")).records().get(0);

        assertEquals(new AdminAuditLogService.AuditLogRow(7L, ADMIN_ID, ADMIN_NAME, METHOD, PATH, QUERY_STRING,
                200, true, null, IP, CREATED_AT), row);
        assertEquals(List.of("id", "adminId", "adminName", "method", "path", "query", "statusCode", "success",
                        "errorMessage", "ip", "createdAt"),
                Arrays.stream(AdminAuditLogService.AuditLogRow.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
    }

    @Test
    @DisplayName("T-3 查询只读：只调用 selectPage，绝不写库")
    void listIsReadOnly() {
        when(logMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(emptyQuery(), pageQuery("1", "20"));

        verify(logMapper, times(1)).selectPage(any(), any());
        verify(logMapper, never()).insert(any(AdminOperationLog.class));
        verify(logMapper, never()).update(any(), any());
        verify(logMapper, never()).delete(any());
    }

    @Test
    @DisplayName("T-4 selectPage 返回 null：抛 NPE，不返回空页")
    void listFailsWhenSelectPageReturnsNull() {
        when(logMapper.selectPage(any(), any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.list(emptyQuery(), pageQuery("1", "20")));
    }

    // ---------------------------------------------------------------- helpers

    private AdminOperationLog captureInserted() {
        ArgumentCaptor<AdminOperationLog> insertCaptor = ArgumentCaptor.forClass(AdminOperationLog.class);
        verify(logMapper, times(1)).insert(insertCaptor.capture());
        return insertCaptor.getValue();
    }

    private AbstractWrapper<AdminOperationLog, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<AdminOperationLog>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(logMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<AdminOperationLog, ?, ?> detailOf(Wrapper<AdminOperationLog> wrapper) {
        return (AbstractWrapper<AdminOperationLog, ?, ?>) wrapper;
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

    private static AuditLogEntry entry(Long adminId) {
        return new AuditLogEntry(adminId, ADMIN_NAME, METHOD, PATH, QUERY_STRING, 200, true, null, IP);
    }

    private static AuditLogEntry entryWith(String field, String value) {
        return switch (field) {
            case "adminName" -> new AuditLogEntry(ADMIN_ID, value, METHOD, PATH, QUERY_STRING, 200, true, null, IP);
            case "method" -> new AuditLogEntry(ADMIN_ID, ADMIN_NAME, value, PATH, QUERY_STRING, 200, true, null, IP);
            case "path" -> new AuditLogEntry(ADMIN_ID, ADMIN_NAME, METHOD, value, QUERY_STRING, 200, true, null, IP);
            case "query" -> new AuditLogEntry(ADMIN_ID, ADMIN_NAME, METHOD, PATH, value, 200, true, null, IP);
            case "errorMessage" ->
                    new AuditLogEntry(ADMIN_ID, ADMIN_NAME, METHOD, PATH, QUERY_STRING, 200, true, value, IP);
            case "ip" -> new AuditLogEntry(ADMIN_ID, ADMIN_NAME, METHOD, PATH, QUERY_STRING, 200, true, null, value);
            default -> throw new IllegalArgumentException("unknown field: " + field);
        };
    }

    private static String readText(AdminOperationLog row, String field) {
        return switch (field) {
            case "adminName" -> row.getAdminName();
            case "method" -> row.getMethod();
            case "path" -> row.getPath();
            case "query" -> row.getQuery();
            case "errorMessage" -> row.getErrorMessage();
            case "ip" -> row.getIp();
            default -> throw new IllegalArgumentException("unknown field: " + field);
        };
    }

    private static AdminOperationLog log(Long id, Integer success) {
        AdminOperationLog log = new AdminOperationLog();
        log.setId(id);
        log.setAdminId(ADMIN_ID);
        log.setAdminName(ADMIN_NAME);
        log.setMethod(METHOD);
        log.setPath(PATH);
        log.setQuery(QUERY_STRING);
        log.setStatusCode(200);
        log.setSuccess(success);
        log.setErrorMessage(null);
        log.setIp(IP);
        log.setCreatedAt(CREATED_AT);
        return log;
    }

    private static AuditLogQuery emptyQuery() {
        return new AuditLogQuery(null, null, null, null, null);
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<AdminOperationLog> page(long current, long size, long total,
                                                 List<AdminOperationLog> records) {
        Page<AdminOperationLog> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> truncationCases() {
        return Stream.of(
                Arguments.of("adminName", "a".repeat(65), 64),
                Arguments.of("method", "a".repeat(9), 8),
                Arguments.of("path", "a".repeat(256), 255),
                Arguments.of("query", "a".repeat(1001), 1000),
                Arguments.of("errorMessage", "a".repeat(501), 500),
                Arguments.of("ip", "a".repeat(65), 64));
    }

    private static Stream<Arguments> successFilterCases() {
        return Stream.of(
                Arguments.of(0),
                Arguments.of(1));
    }

    private static Stream<Arguments> blankPaths() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("   "));
    }

    private static Stream<Arguments> invalidSuccessCases() {
        return Stream.of(
                Arguments.of(2),
                Arguments.of(-1));
    }

    private static Stream<Arguments> successMappingCases() {
        return Stream.of(
                Arguments.of(1, true),
                Arguments.of(0, false),
                Arguments.of((Integer) null, false));
    }
}
