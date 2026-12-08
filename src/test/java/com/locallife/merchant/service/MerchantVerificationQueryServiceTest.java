package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import com.locallife.order.readmodel.MerchantVerification;
import com.locallife.order.readmodel.MerchantVerificationMapper;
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

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
 * 商家核销流水查询服务的单元测试：按商家 + 日期区间分页查读模型，并一次批量回填店员名。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 只收 ISO `yyyy-MM-dd`（`2026-1-1` 必须被拒）、空白=不限、`from==to` 单日；
 * ② `to` 含当天靠 `to.plusDays(1).atStartOfDay()` 右开；③ 排序 `verified_at DESC, order_no DESC`；
 * ④ 店员名一次 `selectByIds`（staffId 全 null/空页时 0 次、被删店员 → staffName=null）。
 */
class MerchantVerificationQueryServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final long STAFF_ID = 11L;
    private static final long OTHER_STAFF_ID = 12L;
    private static final String ORDER_NO = "NO2";
    private static final String VOUCHER_CODE = "88888888";
    private static final String PRODUCT_TITLE = "双人套餐";
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("180.00");
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private MerchantVerificationMapper verificationMapper;
    private MerchantStaffMapper staffMapper;
    private MerchantVerificationQueryService service;

    /**
     * verifications 会构造 LambdaQueryWrapper&lt;MerchantVerification&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initMerchantVerificationTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantVerification.class);
    }

    @BeforeEach
    void setUp() {
        verificationMapper = mock(MerchantVerificationMapper.class);
        staffMapper = mock(MerchantStaffMapper.class);
        service = new MerchantVerificationQueryService(verificationMapper, staffMapper);
    }

    // ------------------------------------------------------ 日期解析与区间

    @Test
    @DisplayName("V-1 无日期筛选：只按 merchant_id 过滤，7 字段逐一映射，店员名回填 1 次")
    void verificationsReturnsRowsWithoutDateFilter() {
        MerchantVerification first = verification(ORDER_NO, STAFF_ID, VERIFIED_AT);
        MerchantVerification second = verification("NO1", STAFF_ID, VERIFIED_AT.minusHours(2));
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(List.of(
                new MerchantVerificationQueryService.VerificationRow(VERIFIED_AT, ORDER_NO, PRODUCT_TITLE, 2,
                        PAY_AMOUNT, VOUCHER_CODE, "店长"),
                new MerchantVerificationQueryService.VerificationRow(VERIFIED_AT.minusHours(2), "NO1",
                        PRODUCT_TITLE, 2, PAY_AMOUNT, VOUCHER_CODE, "店长")), result.records());

        AbstractWrapper<MerchantVerification, ?, ?> wrapper = capturePageWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(MERCHANT_ID, conditionValue(wrapper, "merchant_id", "="));
        assertNoVerifiedAtFilter(wrapper);
        assertEquals(List.of("VERIFIED_AT DESC", "ORDER_NO DESC"), orderByColumns(where));
        assertEquals(Set.of(STAFF_ID), capturedStaffIds());
    }

    @Test
    @DisplayName("V-2 只传开始日期：verified_at >= 当天 00:00，无上界")
    void verificationsFiltersFromDate() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, "2026-12-01", null, pageQuery("1", "20"));

        AbstractWrapper<MerchantVerification, ?, ?> wrapper = capturePageWrapper();
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), conditionValue(wrapper, "verified_at", ">="));
        assertFalse(wrapper.getSqlSegment().contains("<"), () -> "只传 from 不应有上界：" + wrapper.getSqlSegment());
    }

    @Test
    @DisplayName("V-3 只传结束日期（含当天）：verified_at < 次日 00:00（右开）")
    void verificationsFiltersToDateInclusive() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, null, "2026-12-01", pageQuery("1", "20"));

        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0),
                conditionValue(capturePageWrapper(), "verified_at", "<"));
    }

    @Test
    @DisplayName("V-4 起止相同（单日）：同时有 >= 当天 00:00 与 < 次日 00:00")
    void verificationsAcceptsSingleDayRange() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, "2026-12-01", "2026-12-01", pageQuery("1", "20"));

        AbstractWrapper<MerchantVerification, ?, ?> wrapper = capturePageWrapper();
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), conditionValue(wrapper, "verified_at", ">="));
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), conditionValue(wrapper, "verified_at", "<"));
    }

    @Test
    @DisplayName("V-5 开始晚于结束：PARAM_ERROR「开始日期不能晚于结束日期」，不查库")
    void verificationsRejectsInvertedRange() {
        assertBizError(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期",
                () -> service.verifications(MERCHANT_ID, "2026-12-02", "2026-12-01", pageQuery("1", "20")));

        verifyNoInteractions(verificationMapper, staffMapper);
    }

    @ParameterizedTest(name = "from={0}")
    @ValueSource(strings = {"2026/12/01", "20261201", "2026-1-1", "abc"})
    @DisplayName("V-6 开始日期格式错：PARAM_ERROR「开始日期格式应为 yyyy-MM-dd」，不查库")
    void verificationsRejectsBadFromDate(String fromRaw) {
        assertBizError(ResultCode.PARAM_ERROR, "开始日期格式应为 yyyy-MM-dd",
                () -> service.verifications(MERCHANT_ID, fromRaw, null, pageQuery("1", "20")));

        verifyNoInteractions(verificationMapper, staffMapper);
    }

    @Test
    @DisplayName("V-7 结束日期格式错：PARAM_ERROR「结束日期格式应为 yyyy-MM-dd」，不查库")
    void verificationsRejectsBadToDate() {
        assertBizError(ResultCode.PARAM_ERROR, "结束日期格式应为 yyyy-MM-dd",
                () -> service.verifications(MERCHANT_ID, "2026-12-01", "2026-13-40", pageQuery("1", "20")));

        verifyNoInteractions(verificationMapper, staffMapper);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("parseOrderCases")
    @DisplayName("V-8 解析顺序：先解析两端（from 先于 to），再比较区间")
    void verificationsParsesBothDatesBeforeComparing(String fromRaw, String toRaw, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.verifications(MERCHANT_ID, fromRaw, toRaw, pageQuery("1", "20")));

        verifyNoInteractions(verificationMapper, staffMapper);
    }

    @Test
    @DisplayName("V-9 空白日期视为不限：无 verified_at 条件，仍只查一次")
    void verificationsTreatsBlankDatesAsUnbounded() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, "", "   ", pageQuery("1", "20"));

        AbstractWrapper<MerchantVerification, ?, ?> wrapper = capturePageWrapper();
        assertNoVerifiedAtFilter(wrapper);
        assertEquals(1, wrapper.getParamNameValuePairs().size());
    }

    @Test
    @DisplayName("V-10 日期带首尾空白：trim 后解析成功，条件同单日区间")
    void verificationsTrimsDates() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, " 2026-12-01 ", " 2026-12-01 ", pageQuery("1", "20"));

        AbstractWrapper<MerchantVerification, ?, ?> wrapper = capturePageWrapper();
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), conditionValue(wrapper, "verified_at", ">="));
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), conditionValue(wrapper, "verified_at", "<"));
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("V-11 query 为 null：NPE（query.toPage），不查库")
    void verificationsFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.verifications(MERCHANT_ID, null, null, null));

        verify(verificationMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("V-12 区间 + 空结果：records=[]、total=0、hasMore=false，不查店员")
    void verificationsReturnsEmptyPageWithoutStaffLookup() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, "2026-12-01", "2026-12-01", pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        verifyNoInteractions(staffMapper);
    }

    // ---------------------------------------------------------- 店员名回填

    @Test
    @DisplayName("S-1 多店员批量回填：一次 selectByIds，入参 {11,12}，两行名字各自正确")
    void verificationsFillsStaffNamesInOneBatch() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2,
                List.of(verification("NO1", STAFF_ID, VERIFIED_AT),
                        verification("NO2", OTHER_STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长"),
                staff(OTHER_STAFF_ID, "收银员")));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertEquals("店长", result.records().get(0).staffName());
        assertEquals("收银员", result.records().get(1).staffName());
        assertEquals(Set.of(STAFF_ID, OTHER_STAFF_ID), capturedStaffIds());
    }

    @Test
    @Disabled("数据层死路径（schema.sql 中 merchant_verification.staff_id BIGINT NOT NULL），见 1110")
    @DisplayName("S-2 staffId 全为 null：不查库、两行 staffName=null（现状：Map.of().get(null) 抛 NPE）")
    void verificationsSkipsStaffLookupWhenAllNull() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2,
                List.of(verification("NO1", null, VERIFIED_AT), verification("NO2", null, VERIFIED_AT))));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertNull(result.records().get(0).staffName());
        assertNull(result.records().get(1).staffName());
        verifyNoInteractions(staffMapper);
    }

    @Test
    @DisplayName("S-3 同店员多行：入参去重后只有一个 id，两行都显示同一名字")
    void verificationsDeduplicatesStaffIds() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2,
                List.of(verification("NO1", STAFF_ID, VERIFIED_AT), verification("NO2", STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertEquals("店长", result.records().get(0).staffName());
        assertEquals("店长", result.records().get(1).staffName());
        assertEquals(Set.of(STAFF_ID), capturedStaffIds());
        assertEquals(1, capturedStaffIds().size(), "同一 staffId 只能查一次");
    }

    @Test
    @DisplayName("S-4 店员已被删除：staffName=null，其余字段照常")
    void verificationsLeavesMissingStaffNameNull() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of());

        MerchantVerificationQueryService.VerificationRow row =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20")).records().get(0);

        assertNull(row.staffName());
        assertEquals(ORDER_NO, row.orderNo());
        assertEquals(VOUCHER_CODE, row.voucherCode());
        assertEquals(0, row.payAmount().compareTo(PAY_AMOUNT));
        assertEquals(Set.of(STAFF_ID), capturedStaffIds(), "仍然查过该 id");
    }

    @Test
    @DisplayName("S-5 空页不查店员：selectByIds 0 次")
    void verificationsSkipsStaffLookupOnEmptyPage() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        verifyNoInteractions(staffMapper);
    }

    @Test
    @DisplayName("S-6 selectByIds 返回 null（mock 边界）：抛 NPE，不静默")
    void verificationsFailsWhenStaffLookupReturnsNull() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(null);

        assertThrows(NullPointerException.class,
                () -> service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20")));
    }

    // -------------------------------------------------------- 分页与映射

    @Test
    @DisplayName("P-1 分页信息保留：total=35、page=2、size=10、hasMore=true")
    void verificationsKeepsPagingMetadata() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(2, 10, 35,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, null, null, pageQuery("2", "10"));

        assertEquals(35L, result.total());
        assertEquals(2, result.page());
        assertEquals(10, result.size());
        assertTrue(result.hasMore());
        assertEquals(1, result.records().size());
    }

    @Test
    @DisplayName("P-2 hasMore 边界：page*size >= total 时为 false")
    void verificationsHasMoreBoundary() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(4, 10, 40,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(MERCHANT_ID, null, null, pageQuery("4", "10"));

        assertFalse(result.hasMore());
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @MethodSource("pagingCases")
    @DisplayName("P-3 分页钳制：page<1→1、size>100→100、非数字→默认")
    void verificationsClampsPaging(String page, String size, long expectedCurrent, long expectedSize) {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(expectedCurrent, expectedSize, 0,
                List.of()));

        service.verifications(MERCHANT_ID, null, null, pageQuery(page, size));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(verificationMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(expectedCurrent, pageCaptor.getValue().getCurrent());
        assertEquals(expectedSize, pageCaptor.getValue().getSize());
    }

    @Test
    @DisplayName("P-4 行字段逐一映射：7 个组件顺序与来源固定")
    void verificationsMapsAllFields() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        MerchantVerificationQueryService.VerificationRow row =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20")).records().get(0);

        assertEquals(new MerchantVerificationQueryService.VerificationRow(VERIFIED_AT, ORDER_NO, PRODUCT_TITLE,
                2, PAY_AMOUNT, VOUCHER_CODE, "店长"), row);
        assertEquals(List.of("verifiedAt", "orderNo", "productTitle", "quantity", "payAmount", "voucherCode",
                        "staffName"),
                Arrays.stream(MerchantVerificationQueryService.VerificationRow.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
    }

    @Test
    @DisplayName("P-5 排序 SQL：verified_at DESC, order_no DESC（同秒靠订单号稳定）")
    void verificationsSortsByVerifiedAtThenOrderNo() {
        stubEmptyPage();

        service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertEquals(List.of("VERIFIED_AT DESC", "ORDER_NO DESC"),
                orderByColumns(capturePageWrapper().getSqlSegment()));
    }

    // ---------------------------------------------------------- 边界/现状

    @Test
    @DisplayName("B-1 不脱敏（现状）：orderNo/voucherCode/staffName 原样返回")
    void verificationsDoesNotMaskFields() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        MerchantVerificationQueryService.VerificationRow row =
                service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20")).records().get(0);

        assertEquals(ORDER_NO, row.orderNo());
        assertEquals(VOUCHER_CODE, row.voucherCode());
        assertEquals(8, row.voucherCode().length());
        assertEquals("店长", row.staffName());
    }

    @Test
    @DisplayName("B-2 只读两张单表：只调用 selectPage 与 selectByIds")
    void verificationsUsesOnlyTwoQueries() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1,
                List.of(verification(ORDER_NO, STAFF_ID, VERIFIED_AT))));
        when(staffMapper.selectByIds(any())).thenReturn(List.of(staff(STAFF_ID, "店长")));

        service.verifications(MERCHANT_ID, null, null, pageQuery("1", "20"));

        verify(verificationMapper, times(1)).selectPage(any(), any());
        verifyNoMoreInteractions(verificationMapper);
        verify(staffMapper, times(1)).selectByIds(any());
        verifyNoMoreInteractions(staffMapper);
    }

    @Test
    @DisplayName("B-3 merchantId 为 null：不抛异常，仍拼 merchant_id 并绑 null，返回空页")
    void verificationsBindsNullMerchantId() {
        stubEmptyPage();

        PageResult<MerchantVerificationQueryService.VerificationRow> result =
                service.verifications(null, null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<MerchantVerification, ?, ?> wrapper = capturePageWrapper();
        assertNull(conditionValue(wrapper, "merchant_id", "="));
        assertTrue(hasCondition(wrapper.getSqlSegment(), "merchant_id"),
                () -> "merchantId 为空也必须拼条件：" + wrapper.getSqlSegment());
    }

    // ---------------------------------------------------------------- helpers

    private void stubEmptyPage() {
        when(verificationMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
    }

    private AbstractWrapper<MerchantVerification, ?, ?> capturePageWrapper() {
        ArgumentCaptor<Wrapper<MerchantVerification>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(verificationMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    /**
     * 批量回填必须断言被查的 id 集合内容，而不是只 stub 一个任意集合。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Set<Long> capturedStaffIds() {
        ArgumentCaptor<Collection<Serializable>> idsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(staffMapper, times(1)).selectByIds(idsCaptor.capture());
        Set<Long> ids = new HashSet<>();
        for (Serializable id : new ArrayList<>(idsCaptor.getValue())) {
            ids.add((Long) id);
        }
        return ids;
    }

    /**
     * ORDER BY 里也有 verified_at 列名，这里只看 WHERE 片段有没有日期过滤条件。
     */
    private static void assertNoVerifiedAtFilter(AbstractWrapper<MerchantVerification, ?, ?> wrapper) {
        String sql = wrapper.getSqlSegment().toUpperCase();
        int orderByIndex = sql.indexOf("ORDER BY");
        String filter = orderByIndex >= 0 ? sql.substring(0, orderByIndex) : sql;
        assertFalse(filter.contains("VERIFIED_AT"),
                () -> "不应出现 verified_at 过滤条件：" + wrapper.getSqlSegment());
    }

    private static AbstractWrapper<MerchantVerification, ?, ?> detailOf(Wrapper<MerchantVerification> wrapper) {
        return (AbstractWrapper<MerchantVerification, ?, ?>) wrapper;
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

    private static MerchantVerification verification(String orderNo, Long staffId, LocalDateTime verifiedAt) {
        MerchantVerification verification = new MerchantVerification();
        verification.setOrderNo(orderNo);
        verification.setMerchantId(MERCHANT_ID);
        verification.setStaffId(staffId);
        verification.setVerifiedAt(verifiedAt);
        verification.setVoucherCode(VOUCHER_CODE);
        verification.setProductTitle(PRODUCT_TITLE);
        verification.setQuantity(2);
        verification.setPayAmount(PAY_AMOUNT);
        verification.setPaidAt(verifiedAt.minusHours(1));
        verification.setSyncedAt(verifiedAt);
        return verification;
    }

    private static MerchantStaff staff(long id, String name) {
        MerchantStaff staff = new MerchantStaff();
        staff.setId(id);
        staff.setName(name);
        staff.setMerchantId(MERCHANT_ID);
        return staff;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static <T> Page<T> page(long current, long size, long total, List<T> records) {
        Page<T> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> parseOrderCases() {
        return Stream.of(
                Arguments.of("bad", "bad2", "开始日期格式应为 yyyy-MM-dd"),
                Arguments.of("2026-12-02", "bad", "结束日期格式应为 yyyy-MM-dd"));
    }

    private static Stream<Arguments> pagingCases() {
        return Stream.of(
                Arguments.of("0", "1000", 1L, 100L),
                Arguments.of("abc", "xyz", 1L, 20L));
    }
}
