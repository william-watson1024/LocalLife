package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.security.AbuseGuard;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.event.CouponIssuedEvent;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * C 端普通券领取的单元测试：频控、模板上下架、秒杀/定向拦截、库存扣减、每人限领与写券事件。
 * <p>
 * receive 的顺序不可调换：频控 → 模板 → 扣发行量 → 限领 → insert → 事件；扣库存先于限领，
 * 超限依赖事务回滚。这里按 22 个规格测试点锁定异常码/文案、UserCoupon 字段、限量 Wrapper 条件
 * 与事件内容。
 */
class CouponServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long TEMPLATE_ID = 9L;
    private static final String TITLE = "平台券";
    private static final BigDecimal THRESHOLD = new BigDecimal("100.00");
    private static final BigDecimal DISCOUNT = new BigDecimal("10.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private CouponTemplateMapper templateMapper;
    private UserCouponMapper userCouponMapper;
    private AbuseGuard abuseGuard;
    private ApplicationEventPublisher events;
    private CouponService service;

    /**
     * 限领校验会构造 LambdaQueryWrapper&lt;UserCoupon&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initUserCouponTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), UserCoupon.class);
    }

    @BeforeEach
    void setUp() {
        templateMapper = mock(CouponTemplateMapper.class);
        userCouponMapper = mock(UserCouponMapper.class);
        abuseGuard = mock(AbuseGuard.class);
        events = mock(ApplicationEventPublisher.class);
        service = new CouponService(templateMapper, userCouponMapper, abuseGuard, events);
    }

    // ---------------------------------------------------------------- CS-1..6

    @Test
    @DisplayName("CS-1 频控拒绝：429 原样抛出，模板/写券/事件零交互")
    void receiveRejectsRateLimitedUser() {
        BizException limited = new BizException(ResultCode.TOO_MANY_REQUESTS, "领取过于频繁，请 42 秒后再试");
        doThrow(limited).when(abuseGuard).checkCouponReceive(USER_ID);

        BizException thrown = assertThrows(BizException.class, () -> service.receive(USER_ID, TEMPLATE_ID));

        assertEquals(ResultCode.TOO_MANY_REQUESTS.getCode(), thrown.getCode());
        assertEquals("领取过于频繁，请 42 秒后再试", thrown.getMessage());
        verifyNoInteractions(templateMapper, userCouponMapper, events);
    }

    @Test
    @DisplayName("CS-2 模板不存在：NOT_FOUND「coupon not found」，不扣库存")
    void receiveRejectsMissingTemplate() {
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "coupon not found", () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, never()).deductIssuedCount(any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0})
    @DisplayName("CS-3 模板下架（status=0/null）：同为 404「coupon not found」，不扣库存")
    void receiveRejectsOffShelfTemplate(Integer status) {
        CouponTemplate template = template(1, 1, 2, 3, null);
        template.setStatus(status);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);

        assertBizError(ResultCode.NOT_FOUND, "coupon not found", () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, never()).deductIssuedCount(any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @Test
    @DisplayName("CS-4 秒杀券：BIZ_ERROR「该券为秒杀券，请到券页抢购」，不扣库存")
    void receiveRejectsSeckillCoupon() {
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template(1, 2, 2, 3, null));

        assertBizError(ResultCode.BIZ_ERROR, "该券为秒杀券，请到券页抢购",
                () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, never()).deductIssuedCount(any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @Test
    @DisplayName("CS-5 定向券：BIZ_ERROR「该券为定向券，仅由商家发放」，不扣库存")
    void receiveRejectsDirectedCoupon() {
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template(1, 3, 2, 3, null));

        assertBizError(ResultCode.BIZ_ERROR, "该券为定向券，仅由商家发放",
                () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, never()).deductIssuedCount(any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @Test
    @DisplayName("CS-6 扣减 0 行且模板仍上架：BIZ_ERROR「sold out」，不写券不发事件")
    void receiveRejectsSoldOutTemplate() {
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template(1, 1, 2, 3, null));
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "sold out", () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, times(2)).selectById(TEMPLATE_ID);
        verify(userCouponMapper, never()).selectCount(any());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("CS-6b 扣减 0 行且复读发现已下架：BIZ_ERROR「该券已下架」，不写券")
    void receiveRejectsTemplateTakenOffShelfDuringDeduct() {
        CouponTemplate onShelf = template(1, 1, 2, 3, null);
        CouponTemplate offShelf = template(0, 1, 2, 3, null);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(onShelf, offShelf);
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(0);

        assertBizError(ResultCode.BIZ_ERROR, "该券已下架", () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, times(2)).selectById(TEMPLATE_ID);
        verify(userCouponMapper, never()).selectCount(any());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verifyNoInteractions(events);
    }

    // --------------------------------------------------------------- CS-7..11

    @Test
    @DisplayName("CS-7 扣减返回 2：只有 0 才是失败，继续限领与写券")
    void receiveTreatsNonZeroDeductAsSuccess() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(2);

        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);

        assertEquals(Long.valueOf(100L), coupon.getId());
        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
        captureIssuedEvent(USER_ID, 100L, TEMPLATE_ID, TITLE);
    }

    @Test
    @DisplayName("CS-8 达到限领：BIZ_ERROR「最多领取 2 张」，不写券不发事件")
    void receiveRejectsReachedUserLimit() {
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template(1, 1, 2, 3, null));
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.selectCount(any())).thenReturn(2L);

        assertBizError(ResultCode.BIZ_ERROR, "最多领取 2 张", () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(templateMapper, times(1)).deductIssuedCount(TEMPLATE_ID);
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1})
    @DisplayName("CS-9 限领配置 null/0/-1：按 limit=1 处理，报「最多领取 1 张」")
    void receiveDefaultsLimitToOne(Integer perUserLimit) {
        CouponTemplate template = template(1, 1, perUserLimit, 3, null);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.selectCount(any())).thenReturn(1L);

        assertBizError(ResultCode.BIZ_ERROR, "最多领取 1 张", () -> service.receive(USER_ID, TEMPLATE_ID));

        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("CS-10 限领未达到：perUserLimit=3、已领 2 → 继续写券")
    void receiveAllowsBelowLimit() {
        CouponTemplate template = template(1, 1, 3, 3, null);
        stubHappyPath(template);
        when(userCouponMapper.selectCount(any())).thenReturn(2L);

        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);

        assertNotNull(coupon.getId());
        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
        captureIssuedEvent(USER_ID, 100L, TEMPLATE_ID, TITLE);
    }

    @Test
    @DisplayName("CS-11 selectCount 返回 null：视为 0，继续写券")
    void receiveTreatsNullOwnedCountAsZero() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);
        when(userCouponMapper.selectCount(any())).thenReturn(null);

        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);

        assertNotNull(coupon.getId());
        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
    }

    // -------------------------------------------------------------- CS-12..17

    @Test
    @DisplayName("CS-12 正常领取：UserCoupon 字段、事件与过期时间精确")
    void receiveIssuesUserCoupon() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);

        LocalDateTime before = LocalDateTime.now();
        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);
        LocalDateTime after = LocalDateTime.now();

        assertEquals(Long.valueOf(100L), coupon.getId());
        assertEquals(USER_ID, coupon.getUserId());
        assertEquals(TEMPLATE_ID, coupon.getTemplateId());
        assertNull(coupon.getMerchantId());
        assertEquals(THRESHOLD, coupon.getThresholdAmount());
        assertEquals(DISCOUNT, coupon.getDiscountAmount());
        assertEquals(Integer.valueOf(UserCoupon.UNUSED), coupon.getStatus());
        assertNotNull(coupon.getExpireAt());
        assertFalse(coupon.getExpireAt().isBefore(before.plusDays(3)));
        assertFalse(coupon.getExpireAt().isAfter(after.plusDays(3)));
        assertNull(coupon.getRootTaskId());
        assertNull(coupon.getTaskId());
        assertNull(coupon.getBatchNo());
        assertNull(coupon.getOrderNo());
        assertNull(coupon.getUsedAt());
        ArgumentCaptor<UserCoupon> insertCaptor = ArgumentCaptor.forClass(UserCoupon.class);
        verify(userCouponMapper, times(1)).insert(insertCaptor.capture());
        assertSame(coupon, insertCaptor.getValue());
        captureIssuedEvent(USER_ID, 100L, TEMPLATE_ID, TITLE);
    }

    @Test
    @DisplayName("CS-13 商家券（merchantId 非 null）：原样写入 UserCoupon.merchantId")
    void receiveKeepsMerchantId() {
        CouponTemplate template = template(1, 1, 2, 3, 88L);
        stubHappyPath(template);

        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);

        assertEquals(Long.valueOf(88L), coupon.getMerchantId());
        captureIssuedEvent(USER_ID, 100L, TEMPLATE_ID, TITLE);
    }

    @Test
    @DisplayName("CS-14 validDays 为 null：兜底 1 天，仍正常写券并发事件")
    void receiveDefaultsNullValidDaysToOneDay() {
        CouponTemplate template = template(1, 1, 2, null, null);
        stubHappyPath(template);

        LocalDateTime before = LocalDateTime.now();
        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);
        LocalDateTime after = LocalDateTime.now();

        assertFalse(coupon.getExpireAt().isBefore(before.plusDays(1)));
        assertFalse(coupon.getExpireAt().isAfter(after.plusDays(1)));
        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
        captureIssuedEvent(USER_ID, 100L, TEMPLATE_ID, TITLE);
    }

    @Test
    @DisplayName("CS-15 validDays=0：兜底 1 天，expireAt≈now+1 天，正常写券")
    void receiveDefaultsZeroValidDaysToOneDay() {
        CouponTemplate template = template(1, 1, 2, 0, null);
        stubHappyPath(template);

        LocalDateTime before = LocalDateTime.now();
        UserCoupon coupon = service.receive(USER_ID, TEMPLATE_ID);
        LocalDateTime after = LocalDateTime.now();

        assertFalse(coupon.getExpireAt().isBefore(before.plusDays(1)));
        assertFalse(coupon.getExpireAt().isAfter(after.plusDays(1)));
        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
        captureIssuedEvent(USER_ID, 100L, TEMPLATE_ID, TITLE);
    }

    @Test
    @DisplayName("CS-16 写券失败：同一异常原样抛出，不发事件")
    void receivePropagatesInsertFailure() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);
        doThrow(new RuntimeException("db down")).when(userCouponMapper).insert(any(UserCoupon.class));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.receive(USER_ID, TEMPLATE_ID));

        assertEquals("db down", thrown.getMessage());
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("CS-17 发布事件失败：同一异常原样抛出，insert 已执行")
    void receivePropagatesPublishFailure() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);
        RuntimeException failure = new RuntimeException("mq down");
        doThrow(failure).when(events).publishEvent(any(Object.class));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.receive(USER_ID, TEMPLATE_ID));

        assertSame(failure, thrown);
        verify(userCouponMapper, times(1)).insert(any(UserCoupon.class));
    }

    // -------------------------------------------------------------- CS-18..22

    @Test
    @DisplayName("CS-18 templateId 为 null：selectById(null) 返回 null → 404「coupon not found」")
    void receiveRejectsNullTemplateId() {
        when(templateMapper.selectById(isNull())).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "coupon not found", () -> service.receive(USER_ID, null));

        verify(templateMapper, never()).deductIssuedCount(any());
        verifyNoInteractions(userCouponMapper, events);
    }

    @Test
    @DisplayName("CS-19 调用顺序：频控 → 模板 → 扣发行量 → 限领 → insert → 事件")
    void receiveCallsCollaboratorsInOrder() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);

        service.receive(USER_ID, TEMPLATE_ID);

        InOrder ordered = inOrder(abuseGuard, templateMapper, userCouponMapper, events);
        ordered.verify(abuseGuard).checkCouponReceive(USER_ID);
        ordered.verify(templateMapper).selectById(TEMPLATE_ID);
        ordered.verify(templateMapper).deductIssuedCount(TEMPLATE_ID);
        ordered.verify(userCouponMapper).selectCount(any());
        ordered.verify(userCouponMapper).insert(any(UserCoupon.class));
        ordered.verify(events).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("CS-20 重复调用不幂等：两次都写券，insert/事件各两次")
    void receiveIsNotIdempotentAcrossCalls() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.selectCount(any())).thenReturn(0L, 1L);
        AtomicInteger idSeq = new AtomicInteger(100);
        doAnswer(invocation -> {
            UserCoupon coupon = invocation.getArgument(0);
            coupon.setId((long) idSeq.getAndIncrement());
            coupon.setCreatedAt(CREATED_AT);
            return 1;
        }).when(userCouponMapper).insert(any(UserCoupon.class));

        UserCoupon first = service.receive(USER_ID, TEMPLATE_ID);
        UserCoupon second = service.receive(USER_ID, TEMPLATE_ID);

        assertEquals(Long.valueOf(100L), first.getId());
        assertEquals(Long.valueOf(101L), second.getId());
        verify(userCouponMapper, times(2)).insert(any(UserCoupon.class));
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(2)).publishEvent(eventCaptor.capture());
        CouponIssuedEvent firstEvent = (CouponIssuedEvent) eventCaptor.getAllValues().get(0);
        CouponIssuedEvent secondEvent = (CouponIssuedEvent) eventCaptor.getAllValues().get(1);
        assertEquals(Long.valueOf(100L), firstEvent.userCouponId());
        assertEquals(Long.valueOf(101L), secondEvent.userCouponId());
    }

    @Test
    @DisplayName("CS-21 限领查询条件：只含 user_id + template_id，不带状态/任务条件")
    void receiveLimitCountUsesUserAndTemplateOnly() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        stubHappyPath(template);

        service.receive(USER_ID, TEMPLATE_ID);

        ArgumentCaptor<Wrapper<UserCoupon>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userCouponMapper, times(1)).selectCount(wrapperCaptor.capture());
        AbstractWrapper<UserCoupon, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("user_id"));
        assertTrue(where.contains("template_id"));
        assertFalse(where.toUpperCase().contains("STATUS"));
        assertFalse(where.toUpperCase().contains("ROOT_TASK_ID"));
        assertEquals(2, params.size());
        assertTrue(params.containsValue(USER_ID));
        assertTrue(params.containsValue(TEMPLATE_ID));
    }

    @Test
    @DisplayName("CS-22 userId 为 null：服务不校验，写券/事件 userId 均透传 null")
    void receiveWithNullUserIdPassesNullThrough() {
        CouponTemplate template = template(1, 1, 2, 3, null);
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
        doAnswer(invocation -> {
            UserCoupon coupon = invocation.getArgument(0);
            coupon.setId(100L);
            coupon.setCreatedAt(CREATED_AT);
            return 1;
        }).when(userCouponMapper).insert(any(UserCoupon.class));

        UserCoupon coupon = service.receive(null, TEMPLATE_ID);

        assertNull(coupon.getUserId());
        ArgumentCaptor<UserCoupon> insertCaptor = ArgumentCaptor.forClass(UserCoupon.class);
        verify(userCouponMapper, times(1)).insert(insertCaptor.capture());
        assertNull(insertCaptor.getValue().getUserId());
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(1)).publishEvent(eventCaptor.capture());
        assertNull(((CouponIssuedEvent) eventCaptor.getValue()).userId());
        ArgumentCaptor<Wrapper<UserCoupon>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userCouponMapper, times(1)).selectCount(wrapperCaptor.capture());
        AbstractWrapper<UserCoupon, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(wrapper.getSqlSegment().contains("user_id"));
        assertTrue(wrapper.getParamNameValuePairs().isEmpty()
                || wrapper.getParamNameValuePairs().containsValue(null));
    }

    // ---------------------------------------------------------------- helpers

    private void stubHappyPath(CouponTemplate template) {
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(templateMapper.deductIssuedCount(TEMPLATE_ID)).thenReturn(1);
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
        doAnswer(invocation -> {
            UserCoupon coupon = invocation.getArgument(0);
            coupon.setId(100L);
            coupon.setCreatedAt(CREATED_AT);
            return 1;
        }).when(userCouponMapper).insert(any(UserCoupon.class));
    }

    private void captureIssuedEvent(Long expectedUserId, Long expectedCouponId, Long expectedTemplateId,
                                    String expectedTitle) {
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(1)).publishEvent(eventCaptor.capture());
        CouponIssuedEvent event = (CouponIssuedEvent) eventCaptor.getValue();
        assertEquals(expectedUserId, event.userId());
        assertEquals(expectedCouponId, event.userCouponId());
        assertEquals(expectedTemplateId, event.templateId());
        assertEquals(expectedTitle, event.couponTitle());
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<UserCoupon, ?, ?> detailOf(Wrapper<UserCoupon> wrapper) {
        return (AbstractWrapper<UserCoupon, ?, ?>) wrapper;
    }

    private static CouponTemplate template(Integer status, Integer saleMode, Integer perUserLimit,
                                           Integer validDays, Long merchantId) {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setMerchantId(merchantId);
        template.setTitle(TITLE);
        template.setThresholdAmount(THRESHOLD);
        template.setDiscountAmount(DISCOUNT);
        template.setTotalCount(100);
        template.setIssuedCount(0);
        template.setPerUserLimit(perUserLimit);
        template.setValidDays(validDays);
        template.setStatus(status);
        template.setSaleMode(saleMode);
        return template;
    }
}
