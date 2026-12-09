package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 券目录查询服务的单元测试：券中心（上架/非定向/秒杀未结束 + 门槛升序）与「我的券」（状态多值 + 领取倒序）。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 两个 wrapper 的条件与排序；② 券中心**只对 saleMode==2 回填商家名**
 * （普通券 merchantName 恒 null）；③ `statuses` 为空/null 不过滤且**不校验值域**（99 照拼 IN）；
 * ④ 分页结果被就地回填后**原样返回实体**（不是 DTO）；本类不查库存/已领数/是否开始。
 */
class CouponCatalogQueryServiceTest {

    private static final Long USER_ID = 9L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long TEMPLATE_ID = 7L;
    private static final Long FLASH_TEMPLATE_ID = 8L;
    private static final String TITLE = "满100减10";
    private static final BigDecimal THRESHOLD = new BigDecimal("100.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private CouponTemplateMapper templateMapper;
    private UserCouponMapper userCouponMapper;
    private CouponDisplayAssembler display;
    private CouponCatalogQueryService service;

    /**
     * listTemplates 解析 CouponTemplate 的 lambda 列名、myCoupons 解析 UserCoupon 的，两个都要注册。
     */
    @BeforeAll
    static void initCouponTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CouponTemplate.class);
        TableInfoHelper.initTableInfo(assistant, UserCoupon.class);
    }

    @BeforeEach
    void setUp() {
        templateMapper = mock(CouponTemplateMapper.class);
        userCouponMapper = mock(UserCouponMapper.class);
        display = mock(CouponDisplayAssembler.class);
        service = new CouponCatalogQueryService(templateMapper, userCouponMapper, display);
    }

    // ------------------------------------------------------------ listTemplates

    @Test
    @DisplayName("T-1 券中心正常分页：上架 + 非定向 + (普通券 OR 秒杀未结束)，门槛/id 升序")
    void listTemplatesFiltersCatalog() {
        CouponTemplate normal = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        CouponTemplate flash = template(FLASH_TEMPLATE_ID, 2, 1, new BigDecimal("50.00"),
                LocalDateTime.now().plusHours(1));
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(normal, flash)));

        PageResult<CouponTemplate> result = service.listTemplates(pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        AbstractWrapper<CouponTemplate, ?, ?> wrapper = captureTemplateWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(1, conditionValue(wrapper, "status", "="));
        assertTrue(where.toUpperCase().contains("SALE_MODE <>"), () -> "应排除定向券：" + where);
        assertTrue(paramsOf(wrapper).containsValue(3), () -> "sale_mode<> 应绑定 3：" + paramsOf(wrapper));
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(compact.contains("(SALE_MODE=") && compact.contains("OREND_AT>"),
                () -> "普通券 OR 秒杀未结束应在同一括号内：" + where);
        assertEquals(List.of("THRESHOLD_AMOUNT ASC", "ID ASC"), orderByColumns(where));
    }

    @Test
    @DisplayName("T-2 秒杀券回填：fillMerchantNames 1 次，入参只含 saleMode=2 的记录")
    void listTemplatesFillsOnlyFlashCoupons() {
        CouponTemplate normal = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        CouponTemplate flash = template(FLASH_TEMPLATE_ID, 2, 1, THRESHOLD, LocalDateTime.now().plusHours(1));
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(normal, flash)));

        service.listTemplates(pageQuery("1", "20"));

        List<CouponTemplate> targets = capturedMerchantNameTargets();
        assertEquals(List.of(flash), targets);
        assertFalse(targets.contains(normal), "普通券不回填商家名");
    }

    @Test
    @DisplayName("T-3 本页无秒杀券：fillMerchantNames 仍调用 1 次但入参为空，普通券 merchantName 不变")
    void listTemplatesSkipsFillWhenNoFlashCoupon() {
        CouponTemplate normal = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        normal.setMerchantName("保持原值");
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(normal)));

        PageResult<CouponTemplate> result = service.listTemplates(pageQuery("1", "20"));

        assertTrue(capturedMerchantNameTargets().isEmpty());
        assertEquals("保持原值", result.records().get(0).getMerchantName());
    }

    @Test
    @DisplayName("T-4 空页：records=[]、total=0、hasMore=false，回填仍调用 1 次（空列表）")
    void listTemplatesReturnsEmptyPage() {
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<CouponTemplate> result = service.listTemplates(pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        assertTrue(capturedMerchantNameTargets().isEmpty());
    }

    @Test
    @DisplayName("T-5 时间窗参数：end_at > now 的绑定值落在调用前后区间")
    void listTemplatesUsesNowForEndAt() {
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        LocalDateTime before = LocalDateTime.now();
        service.listTemplates(pageQuery("1", "20"));
        LocalDateTime after = LocalDateTime.now();

        Object bound = conditionValue(captureTemplateWrapper(), "end_at", ">");
        assertTrue(bound instanceof LocalDateTime, () -> "end_at 应绑时间：" + bound);
        LocalDateTime now = (LocalDateTime) bound;
        assertFalse(now.isBefore(before), () -> "now 应取调用时刻：" + now);
        assertFalse(now.isAfter(after), () -> "now 应取调用时刻：" + now);
    }

    @Test
    @DisplayName("T-6 分页钳制：PageQuery(0,1000) → 1/100；page=abc → 1/20")
    void listTemplatesClampsPaging() {
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.listTemplates(pageQuery("0", "1000"));
        ArgumentCaptor<Page> firstCaptor = ArgumentCaptor.forClass(Page.class);
        verify(templateMapper, times(1)).selectPage(firstCaptor.capture(), any());
        assertEquals(1L, firstCaptor.getValue().getCurrent());
        assertEquals(100L, firstCaptor.getValue().getSize());

        service.listTemplates(pageQuery("abc", "xyz"));
        ArgumentCaptor<Page> secondCaptor = ArgumentCaptor.forClass(Page.class);
        verify(templateMapper, times(2)).selectPage(secondCaptor.capture(), any());
        assertEquals(1L, secondCaptor.getValue().getCurrent());
        assertEquals(20L, secondCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("T-7 query 为 null：NPE（query.toPage），不查库")
    void listTemplatesFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.listTemplates(null));

        verify(templateMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("T-8 selectPage 返回 null（mock 边界）：抛 NPE，不回填")
    void listTemplatesFailsWhenSelectPageReturnsNull() {
        when(templateMapper.selectPage(any(), any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.listTemplates(pageQuery("1", "20")));

        verify(display, never()).fillMerchantNames(any());
    }

    @Test
    @DisplayName("T-9 回填异常传播：原样抛出，不包装")
    void listTemplatesPropagatesFillFailure() {
        IllegalStateException failure = new IllegalStateException("x");
        when(templateMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(template(TEMPLATE_ID, 1, 1, THRESHOLD, null))));
        doThrowUnchecked(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.listTemplates(pageQuery("1", "20")));

        assertSame(failure, thrown);
    }

    @Test
    @DisplayName("T-10 返回即分页结果：records 与 Page.records 同一引用（就地回填）")
    void listTemplatesReturnsSameRecords() {
        CouponTemplate normal = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        Page<CouponTemplate> raw = page(1, 20, 1, List.of(normal));
        when(templateMapper.selectPage(any(), any())).thenReturn(raw);

        PageResult<CouponTemplate> result = service.listTemplates(pageQuery("1", "20"));

        assertSame(normal, result.records().get(0));
    }

    // --------------------------------------------------------------- myCoupons

    @Test
    @DisplayName("U-1 无状态过滤：默认排除已使用（status <> 2），领取时间/id 倒序，回填 1 次")
    void myCouponsWithoutStatusFilter() {
        when(userCouponMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 2, List.of(userCoupon(1L), userCoupon(2L))));

        PageResult<UserCoupon> result = service.myCoupons(USER_ID, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(2, result.records().size());
        AbstractWrapper<UserCoupon, ?, ?> wrapper = captureUserCouponWrapper();
        String where = wrapper.getSqlSegment();
        assertEquals(USER_ID, conditionValue(wrapper, "user_id", "="));
        assertEquals(UserCoupon.USED, conditionValue(wrapper, "status", "<>"),
                () -> "默认列表必须排除已使用的券：" + where);
        assertFalse(where.toUpperCase().contains("STATUS IN"), () -> "无状态过滤不应有 IN：" + where);
        assertEquals(List.of("CREATED_AT DESC", "ID DESC"), orderByColumns(where));
        assertEquals(2, paramsOf(wrapper).size(), () -> "只绑定 user_id 与 status<>2：" + paramsOf(wrapper));
        List<UserCoupon> targets = capturedUserCouponTargets();
        assertEquals(2, targets.size(), "回填入参应是本页两条");
        assertSame(result.records().get(0), targets.get(0));
        assertSame(result.records().get(1), targets.get(1));
    }

    @Test
    @DisplayName("U-2 显式多状态：status IN 绑定 2、3，不再附加默认排除（领券计数要查已使用）")
    void myCouponsFiltersMultipleStatuses() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.myCoupons(USER_ID, List.of(2, 3), pageQuery("1", "20"));

        AbstractWrapper<UserCoupon, ?, ?> wrapper = captureUserCouponWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(where.toUpperCase().contains("STATUS IN"));
        assertFalse(where.toUpperCase().contains("STATUS <>"), () -> "显式 status 不应再排除 2：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertTrue(params.containsValue(2) && params.containsValue(3), () -> "IN 应绑 2/3：" + params);
    }

    @Test
    @DisplayName("U-3 空状态列表：等同无状态，默认排除已使用，仍只查一次")
    void myCouponsTreatsEmptyStatusesAsNoFilter() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.myCoupons(USER_ID, List.of(), pageQuery("1", "20"));

        AbstractWrapper<UserCoupon, ?, ?> wrapper = captureUserCouponWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("STATUS IN"));
        assertEquals(UserCoupon.USED, conditionValue(wrapper, "status", "<>"));
        assertEquals(2, paramsOf(wrapper).size());
    }

    @Test
    @DisplayName("U-11 只查已使用：status IN 绑定 2，不附加默认排除，供领券计数取全量")
    void myCouponsCanQueryUsedExplicitly() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.myCoupons(USER_ID, List.of(2), pageQuery("1", "20"));

        AbstractWrapper<UserCoupon, ?, ?> wrapper = captureUserCouponWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(where.toUpperCase().contains("STATUS IN"));
        assertFalse(where.toUpperCase().contains("STATUS <>"), () -> "显式查 2 时不应再排除 2：" + where);
        assertEquals(2, paramsOf(wrapper).size(), () -> "只绑定 user_id 与 status IN：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("U-4 单状态过滤：status IN 绑定 0")
    void myCouponsFiltersSingleStatus() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.myCoupons(USER_ID, List.of(0), pageQuery("1", "20"));

        assertTrue(paramsOf(captureUserCouponWrapper()).containsValue(0));
    }

    @Test
    @DisplayName("U-5 空页：records=[]、total=0，回填仍调用 1 次（空列表）")
    void myCouponsReturnsEmptyPage() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<UserCoupon> result = service.myCoupons(USER_ID, List.of(2), pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertTrue(capturedUserCouponTargets().isEmpty());
    }

    @Test
    @DisplayName("U-6 分页钳制：PageQuery(2,500) → current=2、size=100")
    void myCouponsClampsPaging() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(2, 100, 0, List.of()));

        service.myCoupons(USER_ID, null, pageQuery("2", "500"));

        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(userCouponMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(2L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("U-7 query 为 null：NPE，不查库")
    void myCouponsFailsOnNullQuery() {
        assertThrows(NullPointerException.class, () -> service.myCoupons(USER_ID, null, null));

        verify(userCouponMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("U-8 userId 为 null：不抛异常，user_id 绑 null，返回空页")
    void myCouponsBindsNullUserId() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<UserCoupon> result = service.myCoupons(null, null, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        AbstractWrapper<UserCoupon, ?, ?> wrapper = captureUserCouponWrapper();
        assertNull(conditionValue(wrapper, "user_id", "="));
    }

    @Test
    @DisplayName("U-9 不校验状态值域：statuses=[99] 照拼 IN、返回空页（无 400）")
    void myCouponsAcceptsUnknownStatus() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        PageResult<UserCoupon> result = service.myCoupons(USER_ID, List.of(99), pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        assertTrue(paramsOf(captureUserCouponWrapper()).containsValue(99), "99 应原样绑定");
    }

    @Test
    @DisplayName("U-10 回填就地修改：stub 改首条 title，返回值里同一条目已变")
    void myCouponsFillsInPlace() {
        UserCoupon first = userCoupon(1L);
        UserCoupon second = userCoupon(2L);
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));
        doAnswer(invocation -> {
            List<UserCoupon> coupons = invocation.getArgument(0);
            coupons.get(0).setTitle("X");
            return null;
        }).when(display).fillUserCoupons(any());

        PageResult<UserCoupon> result = service.myCoupons(USER_ID, null, pageQuery("1", "20"));

        assertEquals("X", result.records().get(0).getTitle());
        assertSame(first, result.records().get(0));
        assertNull(result.records().get(1).getTitle());
    }

    // ------------------------------------------------------------- 协作/契约

    @Test
    @DisplayName("X-1 回填范围锁定：saleMode=1 与 2 各一时只回填秒杀券")
    void fillScopeOnlyFlashCoupons() {
        CouponTemplate normal = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        CouponTemplate flash = template(FLASH_TEMPLATE_ID, 2, 1, THRESHOLD, LocalDateTime.now().plusHours(1));
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(normal, flash)));

        service.listTemplates(pageQuery("1", "20"));

        assertEquals(1, capturedMerchantNameTargets().size());
        assertEquals(Integer.valueOf(2), capturedMerchantNameTargets().get(0).getSaleMode());
    }

    @Test
    @DisplayName("X-2 我的券回填异常传播：原样抛出，不包装成 BizException")
    void myCouponsPropagatesFillFailure() {
        RuntimeException failure = new RuntimeException("boom");
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(userCoupon(1L))));
        doThrowUncheckedUserCoupons(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.myCoupons(USER_ID, null, pageQuery("1", "20")));

        assertSame(failure, thrown);
    }

    @Test
    @DisplayName("X-3 只读：两个 mapper 只被 selectPage 调用，绝不写库")
    void serviceIsReadOnly() {
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.listTemplates(pageQuery("1", "20"));
        service.myCoupons(USER_ID, null, pageQuery("1", "20"));

        verify(templateMapper, times(1)).selectPage(any(), any());
        verify(userCouponMapper, times(1)).selectPage(any(), any());
        verify(templateMapper, never()).insert(any(CouponTemplate.class));
        verify(templateMapper, never()).update(any(), any());
        verify(templateMapper, never()).delete(any());
        verify(userCouponMapper, never()).insert(any(UserCoupon.class));
        verify(userCouponMapper, never()).update(any(), any());
        verify(userCouponMapper, never()).delete(any());
        verifyNoMoreInteractions(templateMapper);
        verifyNoMoreInteractions(userCouponMapper);
    }

    @Test
    @DisplayName("X-4 返回的是实体：非落库字段 merchantName/title 可直接读写")
    void returnsEntitiesNotViews() {
        CouponTemplate template = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        template.setMerchantName("老王饭店");
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(template)));
        UserCoupon coupon = userCoupon(1L);
        coupon.setTitle(TITLE);
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(coupon)));

        assertEquals("老王饭店", service.listTemplates(pageQuery("1", "20")).records().get(0).getMerchantName());
        assertEquals(TITLE, service.myCoupons(USER_ID, null, pageQuery("1", "20")).records().get(0).getTitle());
    }

    @Test
    @DisplayName("X-5 无归属/存在性校验：任意 userId 都直接下推查询")
    void myCouponsHasNoOwnershipCheck() {
        when(userCouponMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.myCoupons(999L, null, pageQuery("1", "20"));

        assertEquals(999L, conditionValue(captureUserCouponWrapper(), "user_id", "="));
    }

    @Test
    @DisplayName("X-6 「可领」是近似（现状锁定）：售罄券照常返回，wrapper 不查库存/已领数")
    void listTemplatesIgnoresStock() {
        CouponTemplate soldOut = template(TEMPLATE_ID, 1, 1, THRESHOLD, null);
        soldOut.setTotalCount(0);
        soldOut.setIssuedCount(10);
        when(templateMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(soldOut)));

        PageResult<CouponTemplate> result = service.listTemplates(pageQuery("1", "20"));

        assertEquals(1, result.records().size());
        String where = captureTemplateWrapper().getSqlSegment().toUpperCase();
        assertFalse(where.contains("TOTAL_COUNT"), () -> "不按发行量过滤：" + where);
        assertFalse(where.contains("ISSUED_COUNT"), () -> "不按已领数过滤：" + where);
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<CouponTemplate, ?, ?> captureTemplateWrapper() {
        ArgumentCaptor<Wrapper<CouponTemplate>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<CouponTemplate, ?, ?>) wrapperCaptor.getValue();
    }

    private AbstractWrapper<UserCoupon, ?, ?> captureUserCouponWrapper() {
        ArgumentCaptor<Wrapper<UserCoupon>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userCouponMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return (AbstractWrapper<UserCoupon, ?, ?>) wrapperCaptor.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<CouponTemplate> capturedMerchantNameTargets() {
        ArgumentCaptor<List<CouponTemplate>> captor = ArgumentCaptor.forClass(List.class);
        verify(display, times(1)).fillMerchantNames(captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<UserCoupon> capturedUserCouponTargets() {
        ArgumentCaptor<List<UserCoupon>> captor = ArgumentCaptor.forClass(List.class);
        verify(display, times(1)).fillUserCoupons(captor.capture());
        return captor.getValue();
    }

    private void doThrowUnchecked(RuntimeException failure) {
        org.mockito.Mockito.doThrow(failure).when(display).fillMerchantNames(any());
    }

    private void doThrowUncheckedUserCoupons(RuntimeException failure) {
        org.mockito.Mockito.doThrow(failure).when(display).fillUserCoupons(any());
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

    private static CouponTemplate template(Long id, Integer saleMode, Integer status, BigDecimal threshold,
                                           LocalDateTime endAt) {
        CouponTemplate template = new CouponTemplate();
        template.setId(id);
        template.setMerchantId(MERCHANT_ID);
        template.setTitle(TITLE);
        template.setThresholdAmount(threshold);
        template.setDiscountAmount(new BigDecimal("10.00"));
        template.setTotalCount(1000);
        template.setIssuedCount(10);
        template.setPerUserLimit(1);
        template.setValidDays(7);
        template.setStatus(status);
        template.setSaleMode(saleMode);
        template.setEndAt(endAt);
        template.setCreatedAt(CREATED_AT);
        return template;
    }

    private static UserCoupon userCoupon(Long id) {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(id);
        coupon.setUserId(USER_ID);
        coupon.setTemplateId(TEMPLATE_ID);
        coupon.setMerchantId(MERCHANT_ID);
        coupon.setStatus(0);
        coupon.setCreatedAt(CREATED_AT);
        return coupon;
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
}
