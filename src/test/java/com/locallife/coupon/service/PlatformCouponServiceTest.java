package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 平台券服务的单元测试：平台券范围（merchant_id IS NULL）、创建校验、部分更新白名单与状态流转。
 * <p>
 * 平台券与商家券共用 coupon_template 表，所有读写都必须把范围锁在 merchant_id IS NULL；update 的
 * 发行量条件又要防止把总量改到已发放数以下。这里按 24 个规格测试点锁定异常码/文案、落库字段、
 * Wrapper 条件与分页参数。
 */
class PlatformCouponServiceTest {

    private static final long ID = 1L;
    private static final long MERCHANT_ID = 9L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private CouponTemplateMapper templateMapper;
    private PlatformCouponService service;

    /**
     * list/update/updateStatus 都会解析 CouponTemplate 的 lambda 列名，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTemplateTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CouponTemplate.class);
    }

    @BeforeEach
    void setUp() {
        templateMapper = mock(CouponTemplateMapper.class);
        service = new PlatformCouponService(templateMapper);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("LS-1 正常分页：merchant_id IS NULL、id 倒序、无筛选参数")
    void listReturnsPlatformCoupons() {
        CouponTemplate first = platformCoupon(2L, "平台券A", 1);
        CouponTemplate second = platformCoupon(3L, "平台券B", 0);
        Page<CouponTemplate> page = new Page<>(1, 20);
        page.setTotal(100);
        page.setRecords(List.of(first, second));
        when(templateMapper.selectPage(any(), any())).thenReturn(page);

        PageResult<PlatformCouponService.PlatformCouponRow> result =
                service.list(null, null, pageQuery("1", "20"));

        assertEquals(List.of(rowOf(first), rowOf(second)), result.records());
        assertEquals(100L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertTrue(result.hasMore());

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).selectPage(pageCaptor.capture(), wrapperCaptor.capture());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(20L, pageCaptor.getValue().getSize());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        assertTrue(where.contains("MERCHANT_ID IS NULL"));
        assertTrue(hasExactCondition(where, "sale_mode"));
        assertTrue(where.contains("ORDER BY ID DESC"));
        assertFalse(where.contains("STATUS ="));
        assertFalse(where.contains("LIKE"));
        assertEquals(1, wrapper.getParamNameValuePairs().size());
        assertTrue(wrapper.getParamNameValuePairs().containsValue(1));
    }

    @Test
    @DisplayName("LS-2 status + keyword trim：status=0、title LIKE 参数已 trim")
    void listFiltersByStatusAndTrimmedKeyword() {
        when(templateMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<PlatformCouponService.PlatformCouponRow> result =
                service.list(0, " 平台 ", pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.toUpperCase().contains("STATUS ="));
        assertTrue(where.toUpperCase().contains("TITLE LIKE"));
        assertTrue(where.toUpperCase().contains("SALE_MODE"));
        assertEquals(3, params.size());
        assertTrue(params.containsValue(0));
        assertTrue(params.containsValue(1));
        assertTrue(params.values().stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .anyMatch(value -> value.contains("平台") && value.equals(value.trim())));
        assertFalse(params.containsValue(" 平台 "));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("LS-3 非法 status：PARAM_ERROR「券状态不正确」，不查库")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "券状态不正确",
                () -> service.list(status, null, pageQuery("1", "20")));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("LS-4 关键词超过 64：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list(null, "k".repeat(65), pageQuery("1", "20")));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("LS-5 空结果：records 空、total=0、hasMore=false")
    void listReturnsEmptyPage() {
        when(templateMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<PlatformCouponService.PlatformCouponRow> result =
                service.list(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("CR-1 正常创建：trim 标题、merchant_id/saleMode/issuedCount 固定、回读返回")
    void createPersistsPlatformCoupon() {
        when(templateMapper.insert(any(CouponTemplate.class))).thenAnswer(invocation -> {
            CouponTemplate template = invocation.getArgument(0);
            template.setId(10L);
            return 1;
        });
        CouponTemplate saved = platformCoupon(10L, "平台券", 1);
        when(templateMapper.selectById(10L)).thenReturn(saved);

        PlatformCouponService.PlatformCouponRow row = service.create(
                new PlatformCouponService.CreateRequest(" 平台券 ", BigDecimal.ZERO,
                        new BigDecimal("10.00"), 100, 2, 7, 1));

        assertEquals(rowOf(saved), row);
        ArgumentCaptor<CouponTemplate> insertCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templateMapper, times(1)).insert(insertCaptor.capture());
        CouponTemplate inserted = insertCaptor.getValue();
        assertNull(inserted.getMerchantId());
        assertEquals("平台券", inserted.getTitle());
        assertEquals(0, inserted.getThresholdAmount().compareTo(BigDecimal.ZERO));
        assertEquals(new BigDecimal("10.00"), inserted.getDiscountAmount());
        assertEquals(Integer.valueOf(100), inserted.getTotalCount());
        assertEquals(Integer.valueOf(0), inserted.getIssuedCount());
        assertEquals(Integer.valueOf(2), inserted.getPerUserLimit());
        assertEquals(Integer.valueOf(7), inserted.getValidDays());
        assertEquals(Integer.valueOf(1), inserted.getStatus());
        assertEquals(Integer.valueOf(1), inserted.getSaleMode());
        assertNull(inserted.getStartAt());
        assertNull(inserted.getEndAt());
        verify(templateMapper, times(1)).selectById(10L);
    }

    @ParameterizedTest(name = "title={0}")
    @MethodSource("invalidCreateTitles")
    @DisplayName("CR-2 标题非法：PARAM_ERROR「券名称长度为 1-64 个字符」，不 insert")
    void createRejectsInvalidTitle(String title) {
        assertBizError(ResultCode.PARAM_ERROR, "券名称长度为 1-64 个字符",
                () -> service.create(createRequest(title, BigDecimal.ZERO, new BigDecimal("10.00"),
                        100, 2, 7, 1)));

        verifyNoInteractions(templateMapper);
    }

    @ParameterizedTest(name = "threshold={0}, discount={1}")
    @MethodSource("invalidCreateAmounts")
    @DisplayName("CR-3 金额非法：门槛<0 / 优惠<=0 分别报 PARAM_ERROR，不 insert")
    void createRejectsInvalidAmounts(BigDecimal threshold, BigDecimal discount, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.create(createRequest("平台券", threshold, discount, 100, 2, 7, 1)));

        verifyNoInteractions(templateMapper);
    }

    @ParameterizedTest(name = "total={0}, perUser={1}, validDays={2}")
    @MethodSource("invalidCreateRules")
    @DisplayName("CR-4 规则数值非法：发行量/限领/有效天数各自越界报 PARAM_ERROR，不 insert")
    void createRejectsInvalidRules(Integer total, Integer perUser, Integer validDays, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.create(createRequest("平台券", BigDecimal.ZERO, new BigDecimal("10.00"),
                        total, perUser, validDays, 1)));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("CR-5 状态非法：PARAM_ERROR「券状态不正确」，不 insert")
    void createRejectsInvalidStatus() {
        assertBizError(ResultCode.PARAM_ERROR, "券状态不正确",
                () -> service.create(createRequest("平台券", BigDecimal.ZERO, new BigDecimal("10.00"),
                        100, 2, 7, 2)));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("CR-5b status=null：服务层按默认启用落库 status=0")
    void createDefaultsNullStatusToEnabled() {
        when(templateMapper.insert(any(CouponTemplate.class))).thenAnswer(invocation -> {
            CouponTemplate template = invocation.getArgument(0);
            template.setId(10L);
            return 1;
        });
        CouponTemplate saved = platformCoupon(10L, "平台券", 0);
        when(templateMapper.selectById(10L)).thenReturn(saved);

        PlatformCouponService.PlatformCouponRow row = service.create(
                createRequest("平台券", BigDecimal.ZERO, new BigDecimal("10.00"), 100, 2, 7, null));

        ArgumentCaptor<CouponTemplate> insertCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templateMapper, times(1)).insert(insertCaptor.capture());
        assertEquals(Integer.valueOf(0), insertCaptor.getValue().getStatus());
        assertEquals(Integer.valueOf(0), row.status());
    }

    @ParameterizedTest(name = "readBack={0}")
    @MethodSource("invalidCreateReadBacks")
    @DisplayName("CR-6 插入后回读失败（null/商家券）：NOT_FOUND「平台券不存在」，insert 已执行")
    void createFailsWhenReadBackIsNotPlatformCoupon(CouponTemplate readBack) {
        when(templateMapper.insert(any(CouponTemplate.class))).thenAnswer(invocation -> {
            CouponTemplate template = invocation.getArgument(0);
            template.setId(10L);
            return 1;
        });
        when(templateMapper.selectById(10L)).thenReturn(readBack);

        assertBizError(ResultCode.NOT_FOUND, "平台券不存在",
                () -> service.create(createRequest("平台券", BigDecimal.ZERO, new BigDecimal("10.00"),
                        100, 2, 7, 1)));

        verify(templateMapper, times(1)).insert(any(CouponTemplate.class));
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("UP-1 只改标题：SET 仅 title，WHERE id + merchant_id IS NULL")
    void updateOnlyChangesTitle() {
        CouponTemplate current = platformCoupon(ID, "旧名", 0);
        CouponTemplate updated = platformCoupon(ID, "新名", 0);
        when(templateMapper.selectById(ID)).thenReturn(current, updated);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        PlatformCouponService.PlatformCouponRow row = service.update(ID,
                new PlatformCouponService.UpdateRequest(" 新名 ", null, null, null, null, null, null));

        assertEquals(rowOf(updated), row);
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactCondition(where, "id"));
        assertTrue(where.toUpperCase().contains("MERCHANT_ID IS NULL"));
        assertTrue(hasExactCondition(where, "sale_mode"));
        assertTrue(set.contains("title"));
        assertFalse(set.contains("threshold_amount"));
        assertFalse(set.contains("discount_amount"));
        assertFalse(set.contains("total_count"));
        assertFalse(set.contains("per_user_limit"));
        assertFalse(set.contains("valid_days"));
        assertFalse(set.contains("status"));
        assertEquals(3, params.size());
        assertTrue(params.containsValue(ID));
        assertTrue(params.containsValue(1));
        assertTrue(params.containsValue("新名"));
        verify(templateMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("UP-2 多字段更新：SET 含金额/限领/天数/状态，不含 total_count 与 issued_count 条件")
    void updateChangesMultipleFields() {
        CouponTemplate current = platformCoupon(ID, "平台券", 0);
        CouponTemplate updated = platformCoupon(ID, "平台券", 0);
        when(templateMapper.selectById(ID)).thenReturn(current, updated);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        service.update(ID, new PlatformCouponService.UpdateRequest(null, new BigDecimal("10.00"),
                new BigDecimal("5.00"), null, 3, 30, 0));

        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        String set = wrapper.getSqlSet();
        assertTrue(set.contains("threshold_amount"));
        assertTrue(set.contains("discount_amount"));
        assertTrue(set.contains("per_user_limit"));
        assertTrue(set.contains("valid_days"));
        assertTrue(set.contains("status"));
        assertFalse(set.contains("total_count"));
        assertTrue(where.contains("SALE_MODE"));
        assertFalse(where.contains("ISSUED_COUNT <="));
    }

    @Test
    @DisplayName("UP-3 提高发行量：SET total_count=10，WHERE issued_count <= 10")
    void updateIncreasesTotalCountWithGuard() {
        CouponTemplate current = platformCoupon(ID, "平台券", 0);
        CouponTemplate updated = platformCoupon(ID, "平台券", 0);
        when(templateMapper.selectById(ID)).thenReturn(current, updated);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        service.update(ID, new PlatformCouponService.UpdateRequest(null, null, null, 10, null, null, null));

        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(set.contains("total_count"));
        assertTrue(where.contains("ISSUED_COUNT <="));
        assertTrue(where.contains("SALE_MODE"));
        assertEquals(4, params.size());
        assertTrue(params.containsValue(ID));
        assertEquals(2, params.values().stream().filter(value -> value.equals(10)).count(),
                "SET total_count 与 WHERE issued_count 守卫都必须写新总量 10");
    }

    @Test
    @DisplayName("UP-4 发行量低于已发放：BIZ_ERROR「发行量不能小于已发放数量」，不 update")
    void updateRejectsTotalBelowIssued() {
        when(templateMapper.selectById(ID)).thenReturn(platformCoupon(ID, "平台券", 0));

        assertBizError(ResultCode.BIZ_ERROR, "发行量不能小于已发放数量",
                () -> service.update(ID, new PlatformCouponService.UpdateRequest(
                        null, null, null, 3, null, null, null)));

        verify(templateMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("UP-5 所有字段为 null：PARAM_ERROR「没有需要修改的内容」，不 update")
    void updateRejectsEmptyPatch() {
        when(templateMapper.selectById(ID)).thenReturn(platformCoupon(ID, "平台券", 0));

        assertBizError(ResultCode.PARAM_ERROR, "没有需要修改的内容",
                () -> service.update(ID, new PlatformCouponService.UpdateRequest(
                        null, null, null, null, null, null, null)));

        verify(templateMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "target={0}")
    @MethodSource("missingOrMerchantCoupons")
    @DisplayName("UP-6 目标不存在/商家券：NOT_FOUND「平台券不存在」，不 update")
    void updateRejectsMissingOrMerchantCoupon(CouponTemplate target) {
        when(templateMapper.selectById(ID)).thenReturn(target);

        assertBizError(ResultCode.NOT_FOUND, "平台券不存在",
                () -> service.update(ID, new PlatformCouponService.UpdateRequest(
                        "新名", null, null, null, null, null, null)));

        verify(templateMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("staleUpdateCases")
    @DisplayName("UP-7 条件 UPDATE 0 行：平台行返回 fresh；超发/不存在分别报 BIZ/NOT_FOUND")
    void updateResolvesStaleRow(CouponTemplate fresh, String expectedMessage) {
        CouponTemplate current = platformCoupon(ID, "平台券", 0);
        when(templateMapper.selectById(ID)).thenReturn(current).thenReturn(fresh);
        when(templateMapper.update(isNull(), any())).thenReturn(0);

        PlatformCouponService.UpdateRequest request = new PlatformCouponService.UpdateRequest(
                null, null, null, 10, null, null, null);
        if (expectedMessage == null) {
            PlatformCouponService.PlatformCouponRow row = service.update(ID, request);
            assertEquals(rowOf(fresh), row);
        } else {
            assertBizError(expectedMessage.startsWith("发行量") ? ResultCode.BIZ_ERROR : ResultCode.NOT_FOUND,
                    expectedMessage, () -> service.update(ID, request));
        }
        verify(templateMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("UP-7b 仅改标题且 UPDATE 0 行：复核仍是平台券后按成功返回 fresh 行")
    void updateResolvesStaleRowForTitleOnly() {
        CouponTemplate current = platformCoupon(ID, "旧名", 0);
        CouponTemplate fresh = platformCoupon(ID, "旧名", 0);
        when(templateMapper.selectById(ID)).thenReturn(current).thenReturn(fresh);
        when(templateMapper.update(isNull(), any())).thenReturn(0);

        PlatformCouponService.PlatformCouponRow row = service.update(ID,
                new PlatformCouponService.UpdateRequest("新名", null, null, null, null, null, null));

        assertEquals(rowOf(fresh), row);
        verify(templateMapper, times(1)).update(isNull(), any());
        verify(templateMapper, times(2)).selectById(ID);
    }

    @ParameterizedTest(name = "patch={0}")
    @MethodSource("invalidUpdatePatches")
    @DisplayName("UP-8 字段校验失败：PARAM_ERROR 对应文案，不 update")
    void updateRejectsInvalidFields(PlatformCouponService.UpdateRequest request, String expectedMessage) {
        when(templateMapper.selectById(ID)).thenReturn(platformCoupon(ID, "平台券", 0));

        assertBizError(ResultCode.PARAM_ERROR, expectedMessage, () -> service.update(ID, request));

        verify(templateMapper, never()).update(any(), any());
    }

    // ------------------------------------------------------------ updateStatus

    @Test
    @DisplayName("US-1 启用：WHERE id/merchant IS NULL，SET status=1，回读两次")
    void updateStatusEnablesCoupon() {
        CouponTemplate current = platformCoupon(ID, "平台券", 0);
        CouponTemplate updated = platformCoupon(ID, "平台券", 1);
        when(templateMapper.selectById(ID)).thenReturn(current, updated);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        PlatformCouponService.PlatformCouponRow row = service.updateStatus(ID, 1);

        assertEquals(rowOf(updated), row);
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        String set = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasExactCondition(where, "id"));
        assertTrue(where.toUpperCase().contains("MERCHANT_ID IS NULL"));
        assertTrue(hasExactCondition(where, "sale_mode"));
        assertTrue(set.contains("status"));
        assertTrue(params.containsValue(ID));
        assertEquals(2, params.values().stream().filter(value -> value.equals(1)).count(),
                "sale_mode 与 status 都必须写 1");
        verify(templateMapper, times(2)).selectById(ID);
    }

    @Test
    @DisplayName("US-2 停用：SET status=0")
    void updateStatusDisablesCoupon() {
        CouponTemplate current = platformCoupon(ID, "平台券", 1);
        CouponTemplate updated = platformCoupon(ID, "平台券", 0);
        when(templateMapper.selectById(ID)).thenReturn(current, updated);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        PlatformCouponService.PlatformCouponRow row = service.updateStatus(ID, 0);

        assertEquals(rowOf(updated), row);
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(wrapper.getSqlSet().contains("status"));
        assertTrue(wrapper.getSqlSegment().toUpperCase().contains("SALE_MODE"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(0));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(1));
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("US-3 非法状态：PARAM_ERROR「券状态不正确」，不查库不 update")
    void updateStatusRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "券状态不正确", () -> service.updateStatus(ID, status));

        verifyNoInteractions(templateMapper);
    }

    @ParameterizedTest(name = "target={0}")
    @MethodSource("missingOrMerchantCoupons")
    @DisplayName("US-4 目标不存在/商家券：NOT_FOUND「平台券不存在」，不 update")
    void updateStatusRejectsMissingOrMerchantCoupon(CouponTemplate target) {
        when(templateMapper.selectById(ID)).thenReturn(target);

        assertBizError(ResultCode.NOT_FOUND, "平台券不存在", () -> service.updateStatus(ID, 1));

        verify(templateMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "readBack={0}")
    @MethodSource("missingOrMerchantCoupons")
    @DisplayName("US-5 更新后回读失败：NOT_FOUND「平台券不存在」，update 已执行")
    void updateStatusFailsWhenReadBackIsNotPlatformCoupon(CouponTemplate readBack) {
        when(templateMapper.selectById(ID))
                .thenReturn(platformCoupon(ID, "平台券", 0))
                .thenReturn(readBack);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        assertBizError(ResultCode.NOT_FOUND, "平台券不存在", () -> service.updateStatus(ID, 1));

        verify(templateMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("US-6 update 返回 0：影响行数被忽略，仍回读并返回最新行")
    void updateStatusIgnoresZeroAffectedRows() {
        CouponTemplate current = platformCoupon(ID, "平台券", 0);
        CouponTemplate updated = platformCoupon(ID, "平台券", 1);
        when(templateMapper.selectById(ID)).thenReturn(current, updated);
        when(templateMapper.update(isNull(), any())).thenReturn(0);

        PlatformCouponService.PlatformCouponRow row = service.updateStatus(ID, 1);

        assertEquals(rowOf(updated), row);
        verify(templateMapper, times(1)).update(isNull(), any());
        verify(templateMapper, times(2)).selectById(ID);
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<CouponTemplate, ?, ?> detailOf(Wrapper<CouponTemplate> wrapper) {
        return (AbstractWrapper<CouponTemplate, ?, ?>) wrapper;
    }

    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static PlatformCouponService.CreateRequest createRequest(String title, BigDecimal threshold,
                                                                     BigDecimal discount, Integer total,
                                                                     Integer perUser, Integer validDays,
                                                                     Integer status) {
        return new PlatformCouponService.CreateRequest(title, threshold, discount, total, perUser, validDays, status);
    }

    private static CouponTemplate platformCoupon(long id, String title, Integer status) {
        CouponTemplate template = new CouponTemplate();
        template.setId(id);
        template.setMerchantId(null);
        template.setTitle(title);
        template.setThresholdAmount(BigDecimal.ZERO);
        template.setDiscountAmount(new BigDecimal("10.00"));
        template.setTotalCount(100);
        template.setIssuedCount(5);
        template.setPerUserLimit(2);
        template.setValidDays(7);
        template.setStatus(status);
        template.setSaleMode(1);
        template.setCreatedAt(CREATED_AT);
        return template;
    }

    private static CouponTemplate merchantCoupon() {
        CouponTemplate template = platformCoupon(ID, "商家券", 1);
        template.setMerchantId(MERCHANT_ID);
        return template;
    }

    private static CouponTemplate nonPlatformSaleModeCoupon() {
        CouponTemplate template = platformCoupon(ID, "秒杀券", 1);
        template.setSaleMode(2);
        return template;
    }

    private static PlatformCouponService.PlatformCouponRow rowOf(CouponTemplate template) {
        return new PlatformCouponService.PlatformCouponRow(
                template.getId(), template.getTitle(), template.getThresholdAmount(),
                template.getDiscountAmount(), template.getTotalCount(), template.getIssuedCount(),
                template.getPerUserLimit(), template.getValidDays(), template.getStatus(),
                template.getSaleMode(), template.getStartAt(), template.getEndAt(), template.getCreatedAt());
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<CouponTemplate> emptyPage() {
        Page<CouponTemplate> page = new Page<>(1, 20);
        page.setTotal(0);
        page.setRecords(List.of());
        return page;
    }

    private static Stream<Arguments> invalidCreateTitles() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(" "),
                Arguments.of("t".repeat(65)));
    }

    private static Stream<Arguments> invalidCreateAmounts() {
        return Stream.of(
                Arguments.of(null, new BigDecimal("10.00"), "门槛金额不能小于 0"),
                Arguments.of(new BigDecimal("-0.01"), new BigDecimal("10.00"), "门槛金额不能小于 0"),
                Arguments.of(BigDecimal.ZERO, null, "优惠金额必须大于 0"),
                Arguments.of(BigDecimal.ZERO, BigDecimal.ZERO, "优惠金额必须大于 0"),
                Arguments.of(BigDecimal.ZERO, new BigDecimal("-1"), "优惠金额必须大于 0"));
    }

    private static Stream<Arguments> invalidCreateRules() {
        return Stream.of(
                Arguments.of(null, 2, 7, "发行量必须在 1-1000000 之间"),
                Arguments.of(0, 2, 7, "发行量必须在 1-1000000 之间"),
                Arguments.of(1000001, 2, 7, "发行量必须在 1-1000000 之间"),
                Arguments.of(100, null, 7, "每人限领必须在 1-100 之间"),
                Arguments.of(100, 0, 7, "每人限领必须在 1-100 之间"),
                Arguments.of(100, 101, 7, "每人限领必须在 1-100 之间"),
                Arguments.of(100, 2, null, "有效天数必须在 1-365 之间"),
                Arguments.of(100, 2, 0, "有效天数必须在 1-365 之间"),
                Arguments.of(100, 2, 366, "有效天数必须在 1-365 之间"));
    }

    private static Stream<Arguments> invalidCreateReadBacks() {
        return Stream.of(
                Arguments.of((CouponTemplate) null),
                Arguments.of(merchantCoupon()),
                Arguments.of(nonPlatformSaleModeCoupon()));
    }

    private static Stream<Arguments> missingOrMerchantCoupons() {
        return Stream.of(
                Arguments.of((CouponTemplate) null),
                Arguments.of(merchantCoupon()),
                Arguments.of(nonPlatformSaleModeCoupon()));
    }

    private static Stream<Arguments> staleUpdateCases() {
        CouponTemplate fresh = platformCoupon(ID, "平台券", 0);
        fresh.setTotalCount(10);
        CouponTemplate overIssued = platformCoupon(ID, "平台券", 0);
        overIssued.setTotalCount(10);
        overIssued.setIssuedCount(12);
        CouponTemplate notApplied = platformCoupon(ID, "平台券", 0);
        notApplied.setTotalCount(20);
        return Stream.of(
                Arguments.of(fresh, null),
                Arguments.of(overIssued, "发行量不能小于已发放数量"),
                Arguments.of(notApplied, "发行量修改未生效，请重试"),
                Arguments.of((CouponTemplate) null, "平台券不存在"),
                Arguments.of(merchantCoupon(), "平台券不存在"));
    }

    private static Stream<Arguments> invalidUpdatePatches() {
        return Stream.of(
                Arguments.of(new PlatformCouponService.UpdateRequest(" ", null, null, null, null, null, null),
                        "券名称长度为 1-64 个字符"),
                Arguments.of(new PlatformCouponService.UpdateRequest("t".repeat(65), null, null, null, null, null, null),
                        "券名称长度为 1-64 个字符"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, new BigDecimal("-1"), null, null, null, null, null),
                        "门槛金额不能小于 0"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, BigDecimal.ZERO, null, null, null, null),
                        "优惠金额必须大于 0"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, 0, null, null, null),
                        "发行量必须在 1-1000000 之间"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, 1000001, null, null, null),
                        "发行量必须在 1-1000000 之间"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, null, 0, null, null),
                        "每人限领必须在 1-100 之间"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, null, 101, null, null),
                        "每人限领必须在 1-100 之间"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, null, null, 0, null),
                        "有效天数必须在 1-365 之间"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, null, null, 366, null),
                        "有效天数必须在 1-365 之间"),
                Arguments.of(new PlatformCouponService.UpdateRequest(null, null, null, null, null, null, 2),
                        "券状态不正确"),
                Arguments.of(new PlatformCouponService.UpdateRequest(" ", new BigDecimal("-1"), BigDecimal.ZERO,
                                0, 0, 0, 2),
                        "券名称长度为 1-64 个字符"),
                Arguments.of(new PlatformCouponService.UpdateRequest("平台券", new BigDecimal("-1"), BigDecimal.ZERO,
                                0, 0, 0, 2),
                        "门槛金额不能小于 0"),
                Arguments.of(new PlatformCouponService.UpdateRequest("平台券", BigDecimal.ZERO, BigDecimal.ZERO,
                                0, 0, 0, 2),
                        "优惠金额必须大于 0"));
    }
}
