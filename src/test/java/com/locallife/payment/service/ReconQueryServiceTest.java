package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.mapper.ReconDiffMapper;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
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
 * 对账差异查询服务的单元测试：列表（status + billDate 等值过滤、id 倒序）与人工结案（0→1/2）。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 两个方法各自的状态白名单不同（列表 0/1/2；标记只允许 1/2）；
 * ② 条件 UPDATE 同时带 `id` 与 `status = 0`，0 行统一报 1000（重复点击不幂等）；
 * ③ `billDate` 只有**等值**过滤（无区间/渠道/类型/订单号）；④ 无事务、无 insert。
 */
class ReconQueryServiceTest {

    private static final Long DIFF_ID = 10L;
    private static final LocalDate BILL_DATE = LocalDate.of(2026, 12, 1);
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 2, 1, 0);

    private ReconDiffMapper diffMapper;
    private ReconQueryService service;

    /**
     * adminList 构造 LambdaQueryWrapper、markStatus 构造 LambdaUpdateWrapper，必须先注册表元数据。
     */
    @BeforeAll
    static void initReconDiffTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ReconDiff.class);
    }

    @BeforeEach
    void setUp() {
        diffMapper = mock(ReconDiffMapper.class);
        service = new ReconQueryService(diffMapper);
    }

    // ------------------------------------------------------------- adminList

    @Test
    @DisplayName("L-1 正常列表无筛选：无 status/bill_date 条件，id 倒序，实体原样返回")
    void adminListReturnsEntities() {
        ReconDiff first = diff(DIFF_ID, ReconDiff.WAIT);
        ReconDiff second = diff(11L, ReconDiff.HANDLED);
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<ReconDiff> result = service.adminList(null, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
        AbstractWrapper<ReconDiff, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertFalse(hasCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertFalse(hasCondition(where, "bill_date"), () -> "无 billDate 筛选：" + where);
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-2 状态过滤：wrapper 含 status = ?(1)")
    void adminListFiltersByStatus() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(ReconDiff.HANDLED, null, pageQuery("1", "20"));

        assertEquals(ReconDiff.HANDLED, conditionValue(capturePageWrapper(), "status", "="));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {0, 1, 2})
    @DisplayName("L-3 合法状态：0/1/2 都放行并绑定对应值")
    void adminListAcceptsAllStatuses(int status) {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(status, null, pageQuery("1", "20"));

        assertEquals(status, conditionValue(capturePageWrapper(), "status", "="));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("L-4 非法状态：PARAM_ERROR「状态不正确」，不查库")
    void adminListRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.adminList(status, null, pageQuery("1", "20")));

        verifyNoInteractions(diffMapper);
    }

    @Test
    @DisplayName("L-5 账单日过滤：bill_date = ?（等值，非区间）")
    void adminListFiltersByBillDateEquality() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(null, BILL_DATE, pageQuery("1", "20"));

        AbstractWrapper<ReconDiff, ?, ?> wrapper = capturePageWrapper();
        assertEquals(BILL_DATE, conditionValue(wrapper, "bill_date", "="));
        String where = wrapper.getSqlSegment();
        assertFalse(hasComparison(where, "bill_date", ">="), () -> "不应是区间下界：" + where);
        assertFalse(hasComparison(where, "bill_date", "<="), () -> "不应是区间上界：" + where);
        assertFalse(where.toUpperCase().contains("BETWEEN"), () -> "不应是 between：" + where);
    }

    @Test
    @DisplayName("L-6 组合过滤：status 与 bill_date 同时生效")
    void adminListCombinesFilters() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(ReconDiff.WAIT, BILL_DATE, pageQuery("1", "20"));

        AbstractWrapper<ReconDiff, ?, ?> wrapper = capturePageWrapper();
        assertEquals(ReconDiff.WAIT, conditionValue(wrapper, "status", "="));
        assertEquals(BILL_DATE, conditionValue(wrapper, "bill_date", "="));
        assertEquals(2, paramsOf(wrapper).size(), () -> "只绑定两个条件：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-7 空页：records=[]、total=0、hasMore=false")
    void adminListReturnsEmptyPage() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<ReconDiff> result = service.adminList(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
    }

    @Test
    @DisplayName("L-8 分页钳制：PageQuery(0,1000) → 1/100；page=abc → 1/20")
    void adminListClampsPaging() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(null, null, pageQuery("0", "1000"));
        ArgumentCaptor<Page> firstCaptor = ArgumentCaptor.forClass(Page.class);
        verify(diffMapper, times(1)).selectPage(firstCaptor.capture(), any());
        assertEquals(1L, firstCaptor.getValue().getCurrent());
        assertEquals(100L, firstCaptor.getValue().getSize());

        service.adminList(null, null, pageQuery("abc", "xyz"));
        ArgumentCaptor<Page> secondCaptor = ArgumentCaptor.forClass(Page.class);
        verify(diffMapper, times(2)).selectPage(secondCaptor.capture(), any());
        assertEquals(1L, secondCaptor.getValue().getCurrent());
        assertEquals(20L, secondCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("L-9 query 为 null：NPE（query.toPage），不查库")
    void adminListFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.adminList(null, null, null));

        verify(diffMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("L-10 金额原样透传：scale 与值都不改写（不 setScale、不算差值）")
    void adminListKeepsAmountScale() {
        ReconDiff diff = diff(DIFF_ID, ReconDiff.WAIT);
        diff.setLocalAmount(new BigDecimal("100.00"));
        diff.setChannelAmount(new BigDecimal("99.999"));
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(diff)));

        ReconDiff mapped = service.adminList(null, null, pageQuery("1", "20")).records().get(0);

        assertEquals(new BigDecimal("100.00"), mapped.getLocalAmount());
        assertEquals(2, mapped.getLocalAmount().scale());
        assertEquals(new BigDecimal("99.999"), mapped.getChannelAmount());
        assertEquals(3, mapped.getChannelAmount().scale());
    }

    // -------------------------------------------------------------- markStatus

    @Test
    @DisplayName("M-1 标记已处理（0→1）：实体带 status=1，WHERE id + status=0")
    void markStatusHandlesDiff() {
        ReconDiff updated = diff(DIFF_ID, ReconDiff.HANDLED);
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(updated);

        assertSame(updated, service.markStatus(DIFF_ID, ReconDiff.HANDLED));

        ReconDiff patch = captureUpdateEntity();
        assertEquals(Integer.valueOf(ReconDiff.HANDLED), patch.getStatus());
        assertNull(patch.getId(), "id 只出现在 WHERE");
        assertEquals(DIFF_ID, conditionValue(captureUpdateWrapper(), "id", "="), "id 应绑定 10");
        assertEquals(ReconDiff.WAIT, conditionValue(captureUpdateWrapper(), "status", "="),
                "WHERE 必须带 status=0 的乐观条件");
        verify(diffMapper, times(1)).selectById(DIFF_ID);
    }

    @Test
    @DisplayName("M-2 标记已忽略（0→2）：实体带 status=2")
    void markStatusIgnoresDiff() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(diff(DIFF_ID, ReconDiff.IGNORED));

        assertEquals(Integer.valueOf(ReconDiff.IGNORED),
                service.markStatus(DIFF_ID, ReconDiff.IGNORED).getStatus());
        assertEquals(Integer.valueOf(ReconDiff.IGNORED), captureUpdateEntity().getStatus());
    }

    @Test
    @DisplayName("M-3 重复标记：条件更新 0 行 → BIZ_ERROR「差异不存在或已处理」，不回读")
    void markStatusRejectsRepeat() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "差异不存在或已处理",
                () -> service.markStatus(DIFF_ID, ReconDiff.HANDLED));

        verify(diffMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("M-4 目标为待处理：PARAM_ERROR「只能标记为已处理或已忽略」，不 update")
    void markStatusRejectsWaitTarget() {
        assertBizError(ResultCode.PARAM_ERROR, "只能标记为已处理或已忽略",
                () -> service.markStatus(DIFF_ID, ReconDiff.WAIT));

        verifyNoInteractions(diffMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("M-5 目标越界：同一 400 文案，不查库")
    void markStatusRejectsOutOfRangeTarget(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "只能标记为已处理或已忽略",
                () -> service.markStatus(DIFF_ID, status));

        verifyNoInteractions(diffMapper);
    }

    @Test
    @DisplayName("M-6 id 为 null：WHERE id=null → 0 行 → 1000，不 NPE")
    void markStatusToleratesNullId() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "差异不存在或已处理",
                () -> service.markStatus(null, ReconDiff.HANDLED));

        assertNull(conditionValue(captureUpdateWrapper(), "id", "="), "id 应绑定 null");
    }

    @Test
    @DisplayName("M-7 id 不存在：0 行 → 同一 1000 文案")
    void markStatusRejectsMissingDiff() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "差异不存在或已处理",
                () -> service.markStatus(999L, ReconDiff.HANDLED));
    }

    @Test
    @DisplayName("M-8 更新后回读为 null（现状锁定）：方法返回 null，不抛异常")
    void markStatusReturnsNullWhenReadBackMissing() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(null);

        assertNull(service.markStatus(DIFF_ID, ReconDiff.HANDLED));
        verify(diffMapper, times(1)).update(any(ReconDiff.class), any());
    }

    @Test
    @DisplayName("M-9 wrapper 形状：第一实参带 status，SET 为空，WHERE 绑定 id 与 status=0")
    void markStatusWrapperShape() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(diff(DIFF_ID, ReconDiff.HANDLED));

        service.markStatus(DIFF_ID, ReconDiff.HANDLED);

        ReconDiff patch = captureUpdateEntity();
        assertEquals(Integer.valueOf(ReconDiff.HANDLED), patch.getStatus());
        AbstractWrapper<ReconDiff, ?, ?> wrapper = captureUpdateWrapper();
        assertNull(wrapper.getSqlSet(), "本实现把 status 放在实体上，wrapper 不产生 SET 子句");
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertTrue(hasCondition(where, "status"), () -> "WHERE 应含 status：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(params.containsValue(0), () -> "status 应绑定 0：" + params);
    }

    @Test
    @DisplayName("M-10 校验顺序：目标态非法先于存在性，报 400 而不是 1000")
    void markStatusValidatesTargetBeforeLookup() {
        assertBizError(ResultCode.PARAM_ERROR, "只能标记为已处理或已忽略",
                () -> service.markStatus(999L, 3));

        verifyNoInteractions(diffMapper);
    }

    // ------------------------------------------------------------- 协作/契约

    @Test
    @DisplayName("C-1 只动 recon_diff：只调用 update/selectById，无 insert/delete")
    void markStatusOnlyTouchesDiffTable() {
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(diff(DIFF_ID, ReconDiff.HANDLED));

        service.markStatus(DIFF_ID, ReconDiff.HANDLED);

        verify(diffMapper, times(1)).update(any(ReconDiff.class), any());
        verify(diffMapper, times(1)).selectById(DIFF_ID);
        verify(diffMapper, never()).insert(any(ReconDiff.class));
        verify(diffMapper, never()).delete(any());
        verifyNoMoreInteractions(diffMapper);
    }

    @Test
    @DisplayName("C-2 事务边界：类上与 adminList 无 @Transactional，markStatus 有")
    void markStatusIsTransactionalOnly() throws NoSuchMethodException {
        assertFalse(ReconQueryService.class.isAnnotationPresent(Transactional.class), "类上不应有事务");
        assertFalse(ReconQueryService.class
                .getMethod("adminList", Integer.class, LocalDate.class, PageQuery.class)
                .isAnnotationPresent(Transactional.class), "adminList 不应有事务");
        assertTrue(ReconQueryService.class
                .getMethod("markStatus", Long.class, int.class)
                .isAnnotationPresent(Transactional.class), "markStatus 应有事务：更新与回读必须同一事务");
    }

    @Test
    @DisplayName("C-3 返回回读结果：与 selectById 同一引用")
    void markStatusReturnsReadBackEntity() {
        ReconDiff updated = diff(DIFF_ID, ReconDiff.HANDLED);
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(updated);

        assertSame(updated, service.markStatus(DIFF_ID, ReconDiff.HANDLED));
    }

    @Test
    @DisplayName("C-4 无关键词/时间区间：wrapper 不含 LIKE、不含 created_at、bill_date 只有等值")
    void adminListHasNoKeywordOrRange() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(null, BILL_DATE, pageQuery("1", "20"));

        String where = capturePageWrapper().getSqlSegment();
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "没有关键词过滤：" + where);
        assertFalse(where.toUpperCase().contains("CREATED_AT"), () -> "没有时间区间：" + where);
        assertTrue(hasCondition(where, "bill_date"), () -> "只有 bill_date 等值：" + where);
    }

    @Test
    @DisplayName("C-5 不写 insert：差异由 ReconService 落库，本类只读/改状态")
    void serviceNeverInserts() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(diff(DIFF_ID, ReconDiff.HANDLED));

        service.adminList(null, null, pageQuery("1", "20"));
        service.markStatus(DIFF_ID, ReconDiff.HANDLED);

        verify(diffMapper, never()).insert(any(ReconDiff.class));
        verify(diffMapper, times(1)).selectPage(any(), any());
        verify(diffMapper, times(1)).update(any(ReconDiff.class), any());
        verify(diffMapper, times(1)).selectById(DIFF_ID);
        verifyNoMoreInteractions(diffMapper);
    }

    @Test
    @DisplayName("C-6 读写路径分离：selectPage 只在 list，update/selectById 只在 markStatus")
    void readAndWritePathsAreSeparate() {
        when(diffMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.adminList(null, null, pageQuery("1", "20"));
        verify(diffMapper, times(1)).selectPage(any(), any());
        verify(diffMapper, never()).update(any(), any());
        verify(diffMapper, never()).selectById(any());

        when(diffMapper.update(any(ReconDiff.class), any())).thenReturn(1);
        when(diffMapper.selectById(DIFF_ID)).thenReturn(diff(DIFF_ID, ReconDiff.HANDLED));
        service.markStatus(DIFF_ID, ReconDiff.HANDLED);
        verify(diffMapper, times(1)).update(any(ReconDiff.class), any());
        verify(diffMapper, times(1)).selectById(DIFF_ID);
        verify(diffMapper, times(1)).selectPage(any(), any());
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<ReconDiff, ?, ?> capturePageWrapper() {
        ArgumentCaptor<Wrapper<ReconDiff>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(diffMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<ReconDiff, ?, ?>) wrapperCaptor.getValue();
    }

    private AbstractWrapper<ReconDiff, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<ReconDiff>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(diffMapper, times(1)).update(any(ReconDiff.class), wrapperCaptor.capture());
        return (AbstractWrapper<ReconDiff, ?, ?>) wrapperCaptor.getValue();
    }

    private ReconDiff captureUpdateEntity() {
        ArgumentCaptor<ReconDiff> entityCaptor = ArgumentCaptor.forClass(ReconDiff.class);
        verify(diffMapper, times(1)).update(entityCaptor.capture(), any());
        return entityCaptor.getValue();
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

    private static ReconDiff diff(Long id, int status) {
        ReconDiff diff = new ReconDiff();
        diff.setId(id);
        diff.setBillDate(BILL_DATE);
        diff.setChannel("MOCK");
        diff.setOrderNo("NO1");
        diff.setChannelTradeNo("CH1");
        diff.setType(ReconDiff.AMOUNT_MISMATCH);
        diff.setLocalAmount(new BigDecimal("100.00"));
        diff.setChannelAmount(new BigDecimal("99.99"));
        diff.setDetail("金额不一致");
        diff.setStatus(status);
        diff.setCreatedAt(CREATED_AT);
        diff.setUpdatedAt(CREATED_AT);
        return diff;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<ReconDiff> page(long current, long size, long total, List<ReconDiff> records) {
        Page<ReconDiff> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }
}
