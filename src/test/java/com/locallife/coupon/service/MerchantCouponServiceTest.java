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
import com.locallife.coupon.seckill.CouponSeckillService;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商家券服务的单元测试：本店券的创建（普通/定向/秒杀三条落库路径）、分页与上下架。
 * <p>
 * 按规格 27 条测试矩阵锁定：校验顺序与文案原文、落库字段（status 恒 1、issuedCount 恒 0、title trim）、
 * 秒杀券走 insertFlash → afterCreate → prepare 且预热失败降级、list 固定 merchant_id 过滤 + id 倒序、
 * updateStatus 的归属校验/零行 404/秒杀缓存动作与加锁写入。协作者全部 mock，不启 Spring、不连库。
 */
class MerchantCouponServiceTest {

    private static final Long MERCHANT_ID = 9L;
    private static final Long ID = 10L;
    private static final String TITLE = "商家券";
    private static final BigDecimal THRESHOLD = new BigDecimal("100.00");
    private static final BigDecimal DISCOUNT = new BigDecimal("10.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private CouponTemplateMapper templateMapper;
    private CouponSeckillService seckillService;
    private CouponDetailService detailService;
    private CouponDetailIndex detailIndex;
    private MerchantCouponService service;

    /**
     * list/updateStatus 会解析 CouponTemplate 的 lambda 列名，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initCouponTemplateTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                CouponTemplate.class);
    }

    @BeforeEach
    void setUp() {
        templateMapper = mock(CouponTemplateMapper.class);
        seckillService = mock(CouponSeckillService.class);
        detailService = mock(CouponDetailService.class);
        detailIndex = mock(CouponDetailIndex.class);
        service = new MerchantCouponService(templateMapper, seckillService, detailService, detailIndex);
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("C-1 普通券创建：title trim、status 恒 1、issuedCount 恒 0，只走 mapper.insert")
    void createPersistsNormalCoupon() {
        stubInsertWithId();
        MerchantCouponService.CreateCouponRequest request = createRequest(" 满100减10 ", THRESHOLD, DISCOUNT,
                100, 2, 7, 1, null, null);

        CouponTemplate created = service.create(MERCHANT_ID, request);

        ArgumentCaptor<CouponTemplate> insertCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templateMapper, times(1)).insert(insertCaptor.capture());
        CouponTemplate inserted = insertCaptor.getValue();
        assertSame(inserted, created);
        assertEquals(MERCHANT_ID, inserted.getMerchantId());
        assertEquals("满100减10", inserted.getTitle());
        assertEquals(THRESHOLD, inserted.getThresholdAmount());
        assertEquals(DISCOUNT, inserted.getDiscountAmount());
        assertEquals(Integer.valueOf(100), inserted.getTotalCount());
        assertEquals(Integer.valueOf(0), inserted.getIssuedCount());
        assertEquals(Integer.valueOf(2), inserted.getPerUserLimit());
        assertEquals(Integer.valueOf(7), inserted.getValidDays());
        assertEquals(Integer.valueOf(1), inserted.getSaleMode());
        assertEquals(Integer.valueOf(1), inserted.getStatus());
        assertNull(inserted.getStartAt());
        assertNull(inserted.getEndAt());
        verifyNoInteractions(detailIndex, detailService, seckillService);
    }

    @Test
    @DisplayName("C-2 定向券创建：saleMode=3 与普通券同路径，时间必须为空")
    void createPersistsDirectedCoupon() {
        stubInsertWithId();

        CouponTemplate created = service.create(MERCHANT_ID,
                createRequest(TITLE, THRESHOLD, DISCOUNT, 100, 2, 7, 3, null, null));

        ArgumentCaptor<CouponTemplate> insertCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templateMapper, times(1)).insert(insertCaptor.capture());
        CouponTemplate inserted = insertCaptor.getValue();
        assertSame(inserted, created);
        assertEquals(Integer.valueOf(3), inserted.getSaleMode());
        assertEquals(Integer.valueOf(1), inserted.getStatus());
        assertNull(inserted.getStartAt());
        assertNull(inserted.getEndAt());
        verifyNoInteractions(detailIndex, detailService, seckillService);
    }

    @Test
    @DisplayName("C-3 秒杀券创建：insertFlash → afterCreate(10) → prepare(false)，不直接 insert")
    void createPersistsFlashCoupon() {
        stubFlashInsert();
        LocalDateTime startAt = LocalDateTime.now().plusHours(1);
        LocalDateTime endAt = LocalDateTime.now().plusHours(2);
        MerchantCouponService.CreateCouponRequest request = createRequest(TITLE, THRESHOLD, DISCOUNT,
                100, 2, 7, 2, startAt, endAt);

        CouponTemplate created = service.create(MERCHANT_ID, request);

        ArgumentCaptor<CouponTemplate> flashCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(detailIndex, times(1)).insertFlash(flashCaptor.capture());
        CouponTemplate flash = flashCaptor.getValue();
        assertSame(flash, created);
        assertEquals(MERCHANT_ID, flash.getMerchantId());
        assertEquals(Integer.valueOf(2), flash.getSaleMode());
        assertEquals(Integer.valueOf(1), flash.getStatus());
        assertEquals(Integer.valueOf(0), flash.getIssuedCount());
        assertEquals(startAt, flash.getStartAt());
        assertEquals(endAt, flash.getEndAt());
        verify(detailService, times(1)).afterCreate(ID);
        verify(seckillService, times(1)).prepare(flash, false);
        verify(seckillService, never()).evict(any());
        verify(templateMapper, never()).insert(any(CouponTemplate.class));
    }

    @Test
    @DisplayName("C-4 秒杀券预热失败：异常被吞，create 仍返回 tpl")
    void createSwallowsPrepareFailure() {
        stubFlashInsert();
        doThrow(new RuntimeException("redis down")).when(seckillService).prepare(any(CouponTemplate.class), eq(false));

        CouponTemplate created = service.create(MERCHANT_ID, createRequest(TITLE, THRESHOLD, DISCOUNT,
                100, 2, 7, 2, LocalDateTime.now().plusHours(1), LocalDateTime.now().plusHours(2)));

        assertEquals(Integer.valueOf(1), created.getStatus());
        assertEquals(ID, created.getId());
        verify(detailIndex, times(1)).insertFlash(any(CouponTemplate.class));
        verify(detailService, times(1)).afterCreate(ID);
    }

    @ParameterizedTest(name = "title={0}")
    @MethodSource("blankTitles")
    @DisplayName("C-5 标题空白：PARAM_ERROR「请输入券名称」，不落库")
    void createRejectsBlankTitle(String title) {
        assertBizError(ResultCode.PARAM_ERROR, "请输入券名称",
                () -> service.create(MERCHANT_ID, createRequest(title, THRESHOLD, DISCOUNT,
                        100, 2, 7, 1, null, null)));

        verifyNoInteractions(templateMapper, detailIndex, detailService, seckillService);
    }

    @ParameterizedTest(name = "threshold={0}, discount={1}")
    @MethodSource("discountCases")
    @DisplayName("C-6 优惠金额：大于门槛报 400，相等放行且保留 scale")
    void createValidatesDiscountAgainstThreshold(BigDecimal threshold, BigDecimal discount, String expectedError) {
        MerchantCouponService.CreateCouponRequest request = createRequest(TITLE, threshold, discount,
                100, 2, 7, 1, null, null);
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError, () -> service.create(MERCHANT_ID, request));

            verifyNoInteractions(templateMapper, detailIndex, detailService, seckillService);
            return;
        }

        stubInsertWithId();
        CouponTemplate created = service.create(MERCHANT_ID, request);

        ArgumentCaptor<CouponTemplate> insertCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templateMapper, times(1)).insert(insertCaptor.capture());
        assertSame(insertCaptor.getValue(), created);
        assertEquals(threshold, insertCaptor.getValue().getThresholdAmount());
        assertEquals(discount, insertCaptor.getValue().getDiscountAmount());
    }

    @ParameterizedTest(name = "saleMode={0}, startAt={1}, endAt={2}")
    @MethodSource("scheduledNonFlashCases")
    @DisplayName("C-7 非秒杀券携带活动时间：PARAM_ERROR「普通券不需要活动时间」（定向券同文案）")
    void createRejectsScheduleOnNonFlashCoupon(Integer saleMode, LocalDateTime startAt, LocalDateTime endAt) {
        assertBizError(ResultCode.PARAM_ERROR, "普通券不需要活动时间",
                () -> service.create(MERCHANT_ID, createRequest(TITLE, THRESHOLD, DISCOUNT,
                        100, 2, 7, saleMode, startAt, endAt)));

        verifyNoInteractions(templateMapper, detailIndex, detailService, seckillService);
    }

    @ParameterizedTest(name = "startAt={0}, endAt={1}")
    @MethodSource("flashScheduleCases")
    @DisplayName("C-8 秒杀券时间窗：缺时间/不递增/已结束分别报 400，合法窗落库并预热")
    void createValidatesFlashSchedule(LocalDateTime startAt, LocalDateTime endAt, String expectedError) {
        MerchantCouponService.CreateCouponRequest request = createRequest(TITLE, THRESHOLD, DISCOUNT,
                100, 2, 7, 2, startAt, endAt);
        if (expectedError != null) {
            assertBizError(ResultCode.PARAM_ERROR, expectedError, () -> service.create(MERCHANT_ID, request));

            verifyNoInteractions(templateMapper, detailIndex, detailService, seckillService);
            return;
        }

        stubFlashInsert();
        CouponTemplate created = service.create(MERCHANT_ID, request);

        ArgumentCaptor<CouponTemplate> flashCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(detailIndex, times(1)).insertFlash(flashCaptor.capture());
        assertSame(flashCaptor.getValue(), created);
        assertEquals(startAt, flashCaptor.getValue().getStartAt());
        assertEquals(endAt, flashCaptor.getValue().getEndAt());
        verify(detailService, times(1)).afterCreate(ID);
        verify(seckillService, times(1)).prepare(flashCaptor.getValue(), false);
    }

    @ParameterizedTest(name = "saleMode={0}, total={1}, perUser={2}, validDays={3}, title={4}")
    @MethodSource("lenientDtoCases")
    @DisplayName("C-9 服务层不校验 DTO 数值域：越界值原样落库（只有注解才拦）")
    void createSkipsDtoRangeValidation(Integer saleMode, Integer totalCount, Integer perUserLimit,
                                       Integer validDays, String title) {
        stubInsertWithId();

        CouponTemplate created = service.create(MERCHANT_ID, createRequest(title, THRESHOLD, DISCOUNT,
                totalCount, perUserLimit, validDays, saleMode, null, null));

        ArgumentCaptor<CouponTemplate> insertCaptor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templateMapper, times(1)).insert(insertCaptor.capture());
        CouponTemplate inserted = insertCaptor.getValue();
        assertSame(inserted, created);
        assertEquals(saleMode, inserted.getSaleMode(), "saleMode 应原样落库（null 不报错）");
        assertEquals(totalCount, inserted.getTotalCount());
        assertEquals(perUserLimit, inserted.getPerUserLimit());
        assertEquals(validDays, inserted.getValidDays());
        assertEquals(title, inserted.getTitle());
        assertEquals(Integer.valueOf(1), inserted.getStatus());
        verifyNoInteractions(detailIndex, detailService, seckillService);
    }

    @ParameterizedTest(name = "threshold={0}, discount={1}")
    @MethodSource("nullAmountCases")
    @DisplayName("C-10 金额为 null：抛 NullPointerException（非 BizException），不落库")
    void createFailsWithNpeOnNullAmount(BigDecimal threshold, BigDecimal discount) {
        assertThrows(NullPointerException.class,
                () -> service.create(MERCHANT_ID, createRequest(TITLE, threshold, discount, 100, 2, 7, 1, null, null)));

        verifyNoInteractions(templateMapper, detailIndex, detailService, seckillService);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页：固定 merchant_id 过滤、id 倒序、无 status/saleMode 条件")
    void listReturnsMerchantCoupons() {
        CouponTemplate first = template(2L, MERCHANT_ID, 1, 1);
        CouponTemplate second = template(3L, MERCHANT_ID, 1, 0);
        Page<CouponTemplate> page = new Page<>(1, 20);
        page.setTotal(35);
        page.setRecords(List.of(first, second));
        when(templateMapper.selectPage(any(), any())).thenReturn(page);

        PageResult<CouponTemplate> result = service.list(MERCHANT_ID, null, null, pageQuery("1", "20"));

        assertEquals(35L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertTrue(result.hasMore());
        assertEquals(2, result.records().size());
        assertSame(first, result.records().get(0));
        assertSame(second, result.records().get(1));
        assertEquals(Integer.valueOf(1), result.records().get(0).getStatus());
        assertEquals(CREATED_AT, result.records().get(0).getCreatedAt());

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).selectPage(pageCaptor.capture(), wrapperCaptor.capture());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(20L, pageCaptor.getValue().getSize());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "merchant_id"), () -> "应固定过滤本店：" + where);
        assertFalse(hasExactCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertFalse(hasExactCondition(where, "sale_mode"), () -> "无 sale_mode 筛选：" + where);
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 merchant_id：" + params);
        assertTrue(params.containsValue(MERCHANT_ID), () -> "merchant_id 应绑定 9：" + params);
    }

    @Test
    @DisplayName("L-2 status + saleMode 过滤：两个条件都绑定，merchant_id 与排序不变")
    void listFiltersByStatusAndSaleMode() {
        when(templateMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<CouponTemplate> result = service.list(MERCHANT_ID, 0, 2, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());

        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "status"), () -> "应含 status：" + where);
        assertTrue(hasExactCondition(where, "sale_mode"), () -> "应含 sale_mode：" + where);
        assertTrue(hasExactCondition(where, "merchant_id"), () -> "应含 merchant_id：" + where);
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(3, params.size(), () -> "status/sale_mode/merchant_id：" + params);
        assertTrue(params.containsValue(0), () -> "status 应绑定 0：" + params);
        assertTrue(params.containsValue(2), () -> "sale_mode 应绑定 2：" + params);
        assertTrue(params.containsValue(MERCHANT_ID), () -> "merchant_id 应绑定 9：" + params);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("L-3 非法 status：PARAM_ERROR「状态不正确」，不查库")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.list(MERCHANT_ID, status, null, pageQuery("1", "20")));

        verifyNoInteractions(templateMapper);
    }

    @ParameterizedTest(name = "saleMode={0}")
    @ValueSource(ints = {0, 4})
    @DisplayName("L-4 非法 saleMode：PARAM_ERROR「券类型不正确」，不查库")
    void listRejectsInvalidSaleMode(int saleMode) {
        assertBizError(ResultCode.PARAM_ERROR, "券类型不正确",
                () -> service.list(MERCHANT_ID, 0, saleMode, pageQuery("1", "20")));

        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("L-5 merchantId=null：仍拼 merchant_id 并绑定 null，空页返回")
    void listBindsNullMerchantAndReturnsEmpty() {
        when(templateMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<CouponTemplate> result = service.list(null, null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());

        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(hasExactCondition(wrapper.getSqlSegment(), "merchant_id"),
                () -> "merchantId 为空也必须过滤：" + wrapper.getSqlSegment());
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只应绑定 merchant_id：" + params);
        assertTrue(params.containsValue(null), () -> "merchant_id 应绑定 null：" + params);
    }

    // ------------------------------------------------------------ updateStatus

    @Test
    @DisplayName("U-1 普通券下架：SET status=0，WHERE id + merchant_id，无缓存动作")
    void updateStatusOffShelvesNormalCoupon() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 1, 1);
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 0);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(0), tpl.getStatus());
        assertStatusWrapper(captureStatusUpdate(), 0);
        verify(templateMapper, times(1)).selectById(ID);
        verifyNoInteractions(detailService, seckillService);
    }

    @Test
    @DisplayName("U-2 普通券上架：SET status=1，只查一次库且无缓存动作")
    void updateStatusPublishesNormalCoupon() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 1, 0);
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 1);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(1), tpl.getStatus());
        assertStatusWrapper(captureStatusUpdate(), 1);
        verify(templateMapper, times(1)).selectById(ID);
        verifyNoInteractions(detailService, seckillService);
    }

    @Test
    @DisplayName("U-3 秒杀券上架：经 updateAvailability 加锁后 SET status=1，prepare(force=true)")
    void updateStatusPublishesFlashCoupon() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 2, 0);
        tpl.setEndAt(LocalDateTime.now().plusHours(1));
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);
        stubUpdateAvailabilityRuns();

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 1);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(1), tpl.getStatus());
        assertStatusWrapper(captureStatusUpdate(), 1);
        verify(detailService, times(1)).updateAvailability(eq(ID), any());
        verify(seckillService, times(1)).prepare(tpl, true);
        verify(seckillService, never()).evict(any());
        verify(templateMapper, times(1)).selectById(ID);
    }

    @Test
    @DisplayName("U-4 秒杀券下架：经 updateAvailability 后 SET status=0，只 evict(10)")
    void updateStatusOffShelvesFlashCoupon() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 2, 1);
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);
        stubUpdateAvailabilityRuns();

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 0);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(0), tpl.getStatus());
        assertStatusWrapper(captureStatusUpdate(), 0);
        verify(detailService, times(1)).updateAvailability(eq(ID), any());
        verify(seckillService, times(1)).evict(ID);
        verify(seckillService, never()).prepare(any(), anyBoolean());
    }

    @ParameterizedTest(name = "endAt={0}")
    @MethodSource("expiredFlashEnds")
    @DisplayName("U-5 秒杀券活动已结束仍上架：BIZ_ERROR「活动已结束，不能重新上架」")
    void updateStatusRejectsPublishWhenFlashEnded(LocalDateTime endAt) {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 2, 0);
        tpl.setEndAt(endAt);
        when(templateMapper.selectById(ID)).thenReturn(tpl);

        assertBizError(ResultCode.BIZ_ERROR, "活动已结束，不能重新上架",
                () -> service.updateStatus(MERCHANT_ID, ID, 1));

        verify(templateMapper, never()).update(any(), any());
        verifyNoInteractions(detailService, seckillService);
    }

    @Test
    @DisplayName("U-6 秒杀券 endAt=null 重新上架：跳过结束校验，正常上架并 prepare(true)")
    void updateStatusPublishesFlashWithoutEnd() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 2, 0);
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);
        stubUpdateAvailabilityRuns();

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 1);

        assertEquals(Integer.valueOf(1), tpl.getStatus());
        assertSame(tpl, result);
        assertStatusWrapper(captureStatusUpdate(), 1);
        verify(seckillService, times(1)).prepare(tpl, true);
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("foreignOrMissingCoupons")
    @DisplayName("U-7 不存在/别家/平台券：统一 NOT_FOUND「优惠券不存在」，不写库不碰缓存")
    void updateStatusRejectsForeignOrMissingCoupon(CouponTemplate stored, String caseName) {
        when(templateMapper.selectById(ID)).thenReturn(stored);

        assertBizError(ResultCode.NOT_FOUND, "优惠券不存在",
                () -> service.updateStatus(MERCHANT_ID, ID, 1));

        verify(templateMapper, times(1)).selectById(ID);
        verify(templateMapper, never()).update(any(), any());
        verifyNoInteractions(detailService, seckillService);
    }

    @Test
    @DisplayName("U-8 UPDATE 影响 0 行：NOT_FOUND「优惠券不存在」，先抛异常再做缓存动作")
    void updateStatusFailsWhenNoRowUpdated() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 2, 1);
        tpl.setEndAt(LocalDateTime.now().plusHours(1));
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(0);
        stubUpdateAvailabilityRuns();

        assertBizError(ResultCode.NOT_FOUND, "优惠券不存在", () -> service.updateStatus(MERCHANT_ID, ID, 0));

        verify(detailService, times(1)).updateAvailability(eq(ID), any());
        verify(templateMapper, times(1)).update(isNull(), any());
        verify(seckillService, never()).prepare(any(), anyBoolean());
        verify(seckillService, never()).evict(any());
        assertEquals(Integer.valueOf(1), tpl.getStatus(), "UPDATE 失败时不得改写内存状态");
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, 99})
    @DisplayName("U-9 服务层不校验状态值域：status=2/99 照原样写入并返回")
    void updateStatusWritesAnyStatusValue(int status) {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 1, 1);
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, status);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(status), tpl.getStatus());
        assertStatusWrapper(captureStatusUpdate(), status);
        verifyNoInteractions(detailService, seckillService);
    }

    @Test
    @DisplayName("U-10 merchantId 为 null：抛 NullPointerException（非 BizException），不写库")
    void updateStatusFailsWithNpeWhenMerchantMissing() {
        when(templateMapper.selectById(ID)).thenReturn(template(ID, MERCHANT_ID, 1, 1));

        assertThrows(NullPointerException.class, () -> service.updateStatus(null, ID, 1));

        verify(templateMapper, never()).update(any(), any());
        verifyNoInteractions(detailService, seckillService);
    }

    @Test
    @DisplayName("U-11 上架时缓存动作失败：异常被吞，仍返回 status=1")
    void updateStatusSwallowsPrepareFailure() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 2, 0);
        tpl.setEndAt(LocalDateTime.now().plusHours(1));
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);
        stubUpdateAvailabilityRuns();
        doThrow(new RuntimeException("redis down")).when(seckillService).prepare(any(CouponTemplate.class), eq(true));

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 1);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(1), result.getStatus());
        verify(templateMapper, times(1)).update(isNull(), any());
        verify(detailService, times(1)).updateAvailability(eq(ID), any());
    }

    @Test
    @DisplayName("U-12 同值重复下架：status 0→0 仍发一次 UPDATE，无幂等短路")
    void updateStatusRepeatsSameStatus() {
        CouponTemplate tpl = template(ID, MERCHANT_ID, 1, 0);
        when(templateMapper.selectById(ID)).thenReturn(tpl);
        when(templateMapper.update(isNull(), any())).thenReturn(1);

        CouponTemplate result = service.updateStatus(MERCHANT_ID, ID, 0);

        assertSame(tpl, result);
        assertEquals(Integer.valueOf(0), tpl.getStatus());
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(hasExactCondition(wrapper.getSqlSet(), "status"),
                () -> "同值也必须发 SET status：" + wrapper.getSqlSet());
        assertEquals(3, paramsOf(wrapper).size(), "id/merchant_id/status 一个都不能少");
        verifyNoInteractions(detailService, seckillService);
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

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<CouponTemplate, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    /**
     * 精确匹配「某列 = 占位符」，用负向后顾避免 {@code merchant_id} 被 {@code id} 误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    /**
     * 解析 ORDER BY 子句为「列 方向」列表，保证排序列与顺序完全一致。
     */
    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "列表查询必须带 ORDER BY：" + where);
        return java.util.Arrays.stream(where.substring(orderByIndex + "ORDER BY".length()).split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private AbstractWrapper<CouponTemplate, ?, ?> captureStatusUpdate() {
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static void assertStatusWrapper(AbstractWrapper<CouponTemplate, ?, ?> wrapper, int status) {
        String set = wrapper.getSqlSet();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(set, "status"), () -> "SET 应只含 status：" + set);
        assertFalse(hasExactCondition(set, "id"), () -> "id 只能出现在 WHERE：" + set);
        assertTrue(hasExactCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertTrue(hasExactCondition(where, "merchant_id"), () -> "WHERE 应含 merchant_id：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(3, params.size(), () -> "id/merchant_id/status：" + params);
        assertTrue(params.containsValue(ID), () -> "WHERE id 应绑定 10：" + params);
        assertTrue(params.containsValue(MERCHANT_ID), () -> "WHERE merchant_id 应绑定 9：" + params);
        assertTrue(params.containsValue(status), () -> "SET status 应绑定 " + status + "：" + params);
    }

    private void stubInsertWithId() {
        when(templateMapper.insert(any(CouponTemplate.class))).thenAnswer(invocation -> {
            CouponTemplate tpl = invocation.getArgument(0);
            tpl.setId(ID);
            return 1;
        });
    }

    private void stubFlashInsert() {
        doAnswer(invocation -> {
            CouponTemplate tpl = invocation.getArgument(0);
            tpl.setId(ID);
            return null;
        }).when(detailIndex).insertFlash(any(CouponTemplate.class));
    }

    /**
     * 秒杀券路径必须先失效详情缓存再落库，mock 必须真的执行 supplier，否则 persistStatus 不会运行。
     */
    private void stubUpdateAvailabilityRuns() {
        when(detailService.<CouponTemplate>updateAvailability(eq(ID), any())).thenAnswer(invocation -> {
            Supplier<CouponTemplate> supplier = invocation.getArgument(1);
            return supplier.get();
        });
    }

    private static MerchantCouponService.CreateCouponRequest createRequest(String title, BigDecimal thresholdAmount,
                                                                          BigDecimal discountAmount, Integer totalCount,
                                                                          Integer perUserLimit, Integer validDays,
                                                                          Integer saleMode, LocalDateTime startAt,
                                                                          LocalDateTime endAt) {
        return new MerchantCouponService.CreateCouponRequest(title, thresholdAmount, discountAmount, totalCount,
                perUserLimit, validDays, saleMode, startAt, endAt);
    }

    private static CouponTemplate template(long id, Long merchantId, Integer saleMode, Integer status) {
        CouponTemplate template = new CouponTemplate();
        template.setId(id);
        template.setMerchantId(merchantId);
        template.setMerchantName("测试商家");
        template.setTitle(TITLE);
        template.setThresholdAmount(THRESHOLD);
        template.setDiscountAmount(DISCOUNT);
        template.setTotalCount(100);
        template.setIssuedCount(5);
        template.setPerUserLimit(2);
        template.setValidDays(7);
        template.setSaleMode(saleMode);
        template.setStatus(status);
        template.setCreatedAt(CREATED_AT);
        return template;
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

    private static Stream<Arguments> blankTitles() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("   "));
    }

    private static Stream<Arguments> discountCases() {
        return Stream.of(
                Arguments.of(new BigDecimal("10"), new BigDecimal("10.01"), "优惠金额不能大于门槛金额"),
                Arguments.of(new BigDecimal("10"), new BigDecimal("10"), null),
                Arguments.of(new BigDecimal("10.00"), new BigDecimal("10"), null));
    }

    private static Stream<Arguments> scheduledNonFlashCases() {
        LocalDateTime startAt = LocalDateTime.now().plusHours(1);
        LocalDateTime endAt = LocalDateTime.now().plusHours(1);
        return Stream.of(
                Arguments.of(1, startAt, null),
                Arguments.of(1, null, endAt),
                Arguments.of(3, startAt, null),
                Arguments.of(3, null, endAt));
    }

    private static Stream<Arguments> flashScheduleCases() {
        LocalDateTime now = LocalDateTime.now();
        return Stream.of(
                Arguments.of(null, now.plusHours(2), "秒杀券必须设置开始和结束时间"),
                Arguments.of(now.plusHours(1), null, "秒杀券必须设置开始和结束时间"),
                Arguments.of(now.plusHours(1), now.plusHours(1), "开始时间必须早于结束时间"),
                Arguments.of(now.plusHours(2), now.plusHours(1), "开始时间必须早于结束时间"),
                Arguments.of(now.minusHours(1), now.minusSeconds(1), "结束时间必须晚于当前时间"),
                Arguments.of(now.minusHours(1), now, "结束时间必须晚于当前时间"),
                Arguments.of(now.minusDays(1), now.plusDays(1), null));
    }

    private static Stream<Arguments> lenientDtoCases() {
        String tooLongTitle = "t".repeat(65);
        return Stream.of(
                Arguments.of(null, 100, 2, 7, TITLE),
                Arguments.of(99, 100, 2, 7, TITLE),
                Arguments.of(1, 0, 2, 7, TITLE),
                Arguments.of(1, null, 2, 7, TITLE),
                Arguments.of(1, 100, 0, 7, TITLE),
                Arguments.of(1, 100, 2, 0, TITLE),
                Arguments.of(1, 100, 2, 7, tooLongTitle));
    }

    private static Stream<Arguments> nullAmountCases() {
        return Stream.of(
                Arguments.of(null, DISCOUNT),
                Arguments.of(THRESHOLD, null));
    }

    private static Stream<Arguments> expiredFlashEnds() {
        return Stream.of(
                Arguments.of(LocalDateTime.now().minusSeconds(1)),
                Arguments.of(LocalDateTime.now()));
    }

    private static Stream<Arguments> foreignOrMissingCoupons() {
        return Stream.of(
                Arguments.of((CouponTemplate) null, "不存在"),
                Arguments.of(template(ID, 8L, 1, 1), "别家券"),
                Arguments.of(template(ID, null, 1, 1), "平台券"));
    }
}
