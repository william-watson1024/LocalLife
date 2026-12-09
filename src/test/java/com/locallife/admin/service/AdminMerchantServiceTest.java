package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.admin.mapper.AdminMerchantMapper;
import com.locallife.admin.model.AdminMerchantStats;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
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
 * 管理端商家服务的单元测试：详情（基础信息 + 单店/生效佣金率 + 6 组经营统计）与单店佣金率设置/清除。
 * <p>
 * 本类此前零覆盖。矩阵锁三类高风险契约：① 生效费率「单店覆盖优先、否则全局配置」且全局坏配置抛 1000；
 * ② 费率边界（0/1 含端点、stripTrailingZeros 后 ≤4 位小数、落库统一 setScale(4, HALF_UP)）；
 * ③ 6 组统计的 null 兜底只能作用于统计与金额，基础字段原样返回。
 * {@code commissionRate} 必须显式注入，否则 0 会让「全局配置」相关断言假通过。
 */
class AdminMerchantServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final String NAME = "老王饭店";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final BigDecimal DEFAULT_CONFIG_RATE = new BigDecimal("0.10");

    private static final Pattern SET_PATTERN = Pattern.compile("(?<![\\w])([a-z_]+)=#\\{[^}]*?\\.(\\w+)}");

    private MerchantMapper merchantMapper;
    private AdminMerchantMapper adminMerchantMapper;
    private AdminMerchantService service;

    /**
     * updateCommission 会构造 LambdaUpdateWrapper&lt;Merchant&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initMerchantTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                Merchant.class);
    }

    @BeforeEach
    void setUp() {
        merchantMapper = mock(MerchantMapper.class);
        adminMerchantMapper = mock(AdminMerchantMapper.class);
        service = new AdminMerchantService(merchantMapper, adminMerchantMapper);
        ReflectionTestUtils.setField(service, "commissionRate", DEFAULT_CONFIG_RATE);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(null));
        when(adminMerchantMapper.selectProductStats(MERCHANT_ID)).thenReturn(productStats(8L, 6L));
        when(adminMerchantMapper.countStaff(MERCHANT_ID)).thenReturn(staffStats(3L));
        when(adminMerchantMapper.countCouponTemplates(MERCHANT_ID)).thenReturn(couponStats(12L));
        when(adminMerchantMapper.selectOrderStats(MERCHANT_ID))
                .thenReturn(orderStats(20L, new BigDecimal("1500.00")));
        when(adminMerchantMapper.countVerifications(MERCHANT_ID)).thenReturn(verificationStats(9L));
        when(adminMerchantMapper.selectPendingSettlement(MERCHANT_ID))
                .thenReturn(settlementStats(new BigDecimal("320.50"), 2L));
    }

    // ----------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 正常详情：21 字段全量映射，覆盖费率同时用于 commissionRate 与生效值")
    void detailMapsAllFields() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(new BigDecimal("0.05")));

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(new AdminMerchantService.AdminMerchantDetail(MERCHANT_ID, NAME, "美食", "中山路1号",
                "13800000000", "10:00-22:00", 1, 1, new BigDecimal("4.5"), CREATED_AT,
                new BigDecimal("0.05"), new BigDecimal("0.05"),
                8L, 6L, 3L, 12L, 20L, 9L, new BigDecimal("1500.00"), new BigDecimal("320.50"), 2L), detail);
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).selectProductStats(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).countStaff(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).countCouponTemplates(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).selectOrderStats(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).countVerifications(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).selectPendingSettlement(MERCHANT_ID);
    }

    @Test
    @DisplayName("D-2 id 为 null：NOT_FOUND「商家不存在」，两个 mapper 零交互")
    void detailRejectsNullId() {
        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.detail(null));

        verifyNoInteractions(merchantMapper, adminMerchantMapper);
    }

    @Test
    @DisplayName("D-3 商家不存在：同一 404 文案，6 组统计 0 次")
    void detailRejectsMissingMerchant() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.detail(MERCHANT_ID));

        verifyNoInteractions(adminMerchantMapper);
    }

    @ParameterizedTest(name = "status={0}, openStatus={1}")
    @MethodSource("inactiveMerchantStates")
    @DisplayName("D-4 停用/待开业/停业仍可查：本类不按 status/openStatus 过滤")
    void detailIgnoresMerchantState(Integer status, Integer openStatus) {
        Merchant merchant = merchant(null);
        merchant.setStatus(status);
        merchant.setOpenStatus(openStatus);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(status, detail.status());
        assertEquals(openStatus, detail.openStatus());
    }

    @Test
    @DisplayName("D-5 6 组统计全为 null：9 个统计字段分别为 0，不 NPE")
    void detailTreatsNullStatsAsZero() {
        when(adminMerchantMapper.selectProductStats(MERCHANT_ID)).thenReturn(null);
        when(adminMerchantMapper.countStaff(MERCHANT_ID)).thenReturn(null);
        when(adminMerchantMapper.countCouponTemplates(MERCHANT_ID)).thenReturn(null);
        when(adminMerchantMapper.selectOrderStats(MERCHANT_ID)).thenReturn(null);
        when(adminMerchantMapper.countVerifications(MERCHANT_ID)).thenReturn(null);
        when(adminMerchantMapper.selectPendingSettlement(MERCHANT_ID)).thenReturn(null);

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(0L, detail.productCount());
        assertEquals(0L, detail.onShelfCount());
        assertEquals(0L, detail.staffCount());
        assertEquals(0L, detail.couponTemplateCount());
        assertEquals(0L, detail.paidOrderCount());
        assertEquals(0L, detail.verifiedOrderCount());
        assertEquals(0, detail.gmv().compareTo(BigDecimal.ZERO), () -> "gmv=" + detail.gmv());
        assertEquals(0, detail.pendingSettlementAmount().compareTo(BigDecimal.ZERO),
                () -> "pendingSettlementAmount=" + detail.pendingSettlementAmount());
        assertEquals(0L, detail.pendingSettlementCount());
    }

    @Test
    @DisplayName("D-6 统计部分字段为 null：只兜该字段，其余组照常")
    void detailNvlFillsIndividualNulls() {
        when(adminMerchantMapper.selectProductStats(MERCHANT_ID)).thenReturn(productStats(8L, null));

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(8L, detail.productCount());
        assertEquals(0L, detail.onShelfCount(), "onShelfCount 为 null 时兜 0");
        assertEquals(3L, detail.staffCount());
        assertEquals(new BigDecimal("1500.00"), detail.gmv());
    }

    @Test
    @DisplayName("D-7 无覆盖值走全局配置：commissionRate=null、生效值=配置 0.10")
    void detailFallsBackToConfiguredRate() {
        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertNull(detail.commissionRate());
        assertEquals(0, detail.effectiveCommissionRate().compareTo(DEFAULT_CONFIG_RATE),
                () -> "生效值应为配置 0.10：" + detail.effectiveCommissionRate());
    }

    @Test
    @DisplayName("D-8 覆盖值优先于配置：配置 0.10 不参与，生效值=0.25")
    void detailPrefersMerchantOverride() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(new BigDecimal("0.25")));

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(0, detail.commissionRate().compareTo(new BigDecimal("0.25")));
        assertEquals(0, detail.effectiveCommissionRate().compareTo(new BigDecimal("0.25")));
    }

    @Test
    @DisplayName("D-9 全局配置为 null：BIZ_ERROR「佣金率配置 settlement.commission-rate 必须在 0 到 1 之间」")
    void detailRejectsNullConfiguredRate() {
        ReflectionTestUtils.setField(service, "commissionRate", null);

        assertBizError(ResultCode.BIZ_ERROR, "佣金率配置 settlement.commission-rate 必须在 0 到 1 之间",
                () -> service.detail(MERCHANT_ID));
    }

    @ParameterizedTest(name = "configuredRate={0}")
    @MethodSource("outOfRangeConfigRates")
    @DisplayName("D-10 全局配置越界：同一 1000 文案")
    void detailRejectsOutOfRangeConfiguredRate(BigDecimal configuredRate) {
        ReflectionTestUtils.setField(service, "commissionRate", configuredRate);

        assertBizError(ResultCode.BIZ_ERROR, "佣金率配置 settlement.commission-rate 必须在 0 到 1 之间",
                () -> service.detail(MERCHANT_ID));
    }

    @ParameterizedTest(name = "configuredRate={0}")
    @MethodSource("boundaryConfigRates")
    @DisplayName("D-11 全局配置边界：0 与 1 都合法，生效值等于注入值")
    void detailAcceptsBoundaryConfiguredRate(BigDecimal configuredRate) {
        ReflectionTestUtils.setField(service, "commissionRate", configuredRate);

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(0, detail.effectiveCommissionRate().compareTo(configuredRate));
    }

    @Test
    @DisplayName("D-12 基础字段不兜底：rating/createdAt/status/openStatus 为空时原样返回 null")
    void detailKeepsNullBaseFields() {
        Merchant merchant = merchant(null);
        merchant.setRating(null);
        merchant.setCreatedAt(null);
        merchant.setStatus(null);
        merchant.setOpenStatus(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertNull(detail.rating());
        assertNull(detail.createdAt());
        assertNull(detail.status());
        assertNull(detail.openStatus());
        assertEquals(8L, detail.productCount(), "统计仍照常兜底");
    }

    // --------------------------------------------------------- updateCommission

    @Test
    @DisplayName("U-1 正常设置费率：SET commission_rate=0.1234，WHERE id=5，回读再查一次")
    void updateCommissionPersistsRate() {
        Merchant merchant = merchant(null);
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(merchant, merchant(new BigDecimal("0.1234")));
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        AdminMerchantService.AdminMerchantDetail detail = service.updateCommission(MERCHANT_ID,
                new BigDecimal("0.1234"));

        assertEquals(0, detail.commissionRate().compareTo(new BigDecimal("0.1234")));
        AbstractWrapper<Merchant, ?, ?> wrapper = captureUpdateWrapper();
        BigDecimal stored = (BigDecimal) setValues(wrapper).get("commission_rate");
        assertEquals(0, stored.compareTo(new BigDecimal("0.1234")), () -> "SET 值：" + stored);
        assertEquals(4, stored.scale(), "落库统一 4 位小数");
        assertTrue(hasCondition(wrapper.getSqlSegment(), "id"), () -> "WHERE 应含 id：" + wrapper.getSqlSegment());
        assertTrue(paramsOf(wrapper).containsValue(MERCHANT_ID));
        verify(merchantMapper, times(2)).selectById(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).selectProductStats(MERCHANT_ID);
    }

    @Test
    @DisplayName("U-2 清除覆盖值：SET commission_rate=null，回读后生效值回到全局 0.10")
    void updateCommissionClearsOverride() {
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(merchant(new BigDecimal("0.05")), merchant(null));
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        AdminMerchantService.AdminMerchantDetail detail = service.updateCommission(MERCHANT_ID, null);

        Map<String, Object> values = setValues(captureUpdateWrapper());
        assertTrue(values.containsKey("commission_rate"), "必须显式 SET 该列以清空：" + values);
        assertNull(values.get("commission_rate"));
        assertNull(detail.commissionRate());
        assertEquals(0, detail.effectiveCommissionRate().compareTo(DEFAULT_CONFIG_RATE));
    }

    @ParameterizedTest(name = "rate={0}")
    @MethodSource("boundaryRates")
    @DisplayName("U-3 费率边界 0 与 1：允许，落库 0.0000 / 1.0000")
    void updateCommissionAcceptsBoundaryRates(BigDecimal rate, BigDecimal expectedStored) {
        Merchant merchant = merchant(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant, merchant);
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        service.updateCommission(MERCHANT_ID, rate);

        BigDecimal stored = (BigDecimal) setValues(captureUpdateWrapper()).get("commission_rate");
        assertEquals(0, stored.compareTo(expectedStored), () -> "SET 值：" + stored);
        assertEquals(4, stored.scale());
    }

    @Test
    @DisplayName("U-4 小于 0：PARAM_ERROR「佣金率必须在 0 到 1 之间」，不 update")
    void updateCommissionRejectsNegativeRate() {
        assertBizError(ResultCode.PARAM_ERROR, "佣金率必须在 0 到 1 之间",
                () -> service.updateCommission(MERCHANT_ID, new BigDecimal("-0.0001")));

        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-5 大于 1：PARAM_ERROR 同一文案，不 update")
    void updateCommissionRejectsRateAboveOne() {
        assertBizError(ResultCode.PARAM_ERROR, "佣金率必须在 0 到 1 之间",
                () -> service.updateCommission(MERCHANT_ID, new BigDecimal("1.0001")));

        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-6 小数位超限：0.12345 → PARAM_ERROR「佣金率最多 4 位小数」，不 update")
    void updateCommissionRejectsTooManyDecimals() {
        assertBizError(ResultCode.PARAM_ERROR, "佣金率最多 4 位小数",
                () -> service.updateCommission(MERCHANT_ID, new BigDecimal("0.12345")));

        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-7 正好 4 位小数：允许并原样落库")
    void updateCommissionAcceptsFourDecimals() {
        Merchant merchant = merchant(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant, merchant);
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        service.updateCommission(MERCHANT_ID, new BigDecimal("0.1234"));

        BigDecimal stored = (BigDecimal) setValues(captureUpdateWrapper()).get("commission_rate");
        assertEquals(0, stored.compareTo(new BigDecimal("0.1234")));
        assertEquals(4, stored.scale());
    }

    @Test
    @DisplayName("U-8 尾随零不算超限：0.12340 按 strip 后 4 位放行，落库 0.1234")
    void updateCommissionIgnoresTrailingZeros() {
        Merchant merchant = merchant(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant, merchant);
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        service.updateCommission(MERCHANT_ID, new BigDecimal("0.12340"));

        BigDecimal stored = (BigDecimal) setValues(captureUpdateWrapper()).get("commission_rate");
        assertEquals(0, stored.compareTo(new BigDecimal("0.1234")), () -> "SET 值：" + stored);
        assertEquals(4, stored.scale());
    }

    @ParameterizedTest(name = "rate={0}")
    @MethodSource("normalizationCases")
    @DisplayName("U-9 归一化到 4 位：0.1/0.10 → 0.1000，1E-2 → 0.0100")
    void updateCommissionNormalizesScale(BigDecimal rate, BigDecimal expectedStored) {
        Merchant merchant = merchant(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant, merchant);
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        service.updateCommission(MERCHANT_ID, rate);

        BigDecimal stored = (BigDecimal) setValues(captureUpdateWrapper()).get("commission_rate");
        assertEquals(0, stored.compareTo(expectedStored), () -> "SET 值：" + stored);
        assertEquals(4, stored.scale(), () -> "scale 应归一为 4：" + stored);
    }

    @Test
    @DisplayName("U-10 id 为 null：NOT_FOUND「商家不存在」，不查库不 update")
    void updateCommissionRejectsNullId() {
        assertBizError(ResultCode.NOT_FOUND, "商家不存在",
                () -> service.updateCommission(null, new BigDecimal("0.1")));

        verifyNoInteractions(merchantMapper, adminMerchantMapper);
    }

    @Test
    @DisplayName("U-11 商家不存在：404「商家不存在」，不 update，6 组统计 0 次")
    void updateCommissionRejectsMissingMerchant() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在",
                () -> service.updateCommission(MERCHANT_ID, new BigDecimal("0.1")));

        verify(merchantMapper, never()).update(any(), any());
        verifyNoInteractions(adminMerchantMapper);
    }

    @Test
    @DisplayName("U-12 校验顺序：目标不存在优先于费率校验，报 404 而不是 400")
    void updateCommissionChecksTargetBeforeRate() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在",
                () -> service.updateCommission(MERCHANT_ID, new BigDecimal("-1")));

        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-13 同值更新影响 0 行：影响行数被忽略，仍返回详情")
    void updateCommissionIgnoresZeroAffectedRows() {
        Merchant merchant = merchant(new BigDecimal("0.1000"));
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant, merchant);
        when(merchantMapper.update(isNull(), any())).thenReturn(0);

        AdminMerchantService.AdminMerchantDetail detail = service.updateCommission(MERCHANT_ID,
                new BigDecimal("0.1"));

        assertEquals(0, detail.commissionRate().compareTo(new BigDecimal("0.1")));
        verify(merchantMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("A-1 通过审核：SET audit_status=1、audit_remark(trim)、audit_at，selectById 2 次（存在性 + 回读）")
    void auditApprovesMerchant() {
        Merchant pending = pendingMerchant();
        Merchant approved = auditedMerchant(Merchant.AUDIT_APPROVED, "资料齐全");
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(pending, approved);
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        Merchant result = service.audit(MERCHANT_ID, true, " 资料齐全 ");

        Map<String, Object> set = setValues(captureUpdateWrapper());
        assertEquals(1, set.get("audit_status"));
        assertEquals("资料齐全", set.get("audit_remark"));
        assertTrue(set.get("audit_at") instanceof LocalDateTime, () -> "audit_at 应为服务器时间：" + set);
        assertSame(approved, result);
        verify(merchantMapper, times(2)).selectById(MERCHANT_ID);
    }

    @Test
    @DisplayName("A-2 驳回：SET audit_status=2，备注 trim 后落库")
    void auditRejectsMerchantWithTrimmedRemark() {
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(pendingMerchant(), auditedMerchant(Merchant.AUDIT_REJECTED, "执照不清"));
        when(merchantMapper.update(isNull(), any())).thenReturn(1);

        service.audit(MERCHANT_ID, false, " 执照不清 ");

        Map<String, Object> set = setValues(captureUpdateWrapper());
        assertEquals(2, set.get("audit_status"));
        assertEquals("执照不清", set.get("audit_remark"));
    }

    @Test
    @DisplayName("A-3 重复审核（已通过）：PARAM_ERROR「该商家已通过审核」，不 update")
    void auditRejectsAlreadyApproved() {
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(auditedMerchant(Merchant.AUDIT_APPROVED, "资料齐全"));

        assertBizError(ResultCode.PARAM_ERROR, "该商家已通过审核",
                () -> service.audit(MERCHANT_ID, true, "再通过一次"));

        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("A-4 备注 201 字 → 400「审核备注最多 200 字」；id 查不到 → 404「商家不存在」")
    void auditRejectsInvalidRemarkAndMissingMerchant() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(pendingMerchant());

        assertBizError(ResultCode.PARAM_ERROR, "审核备注最多 200 字",
                () -> service.audit(MERCHANT_ID, true, "k".repeat(201)));
        verify(merchantMapper, never()).update(any(), any());

        when(merchantMapper.selectById(999L)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在", () -> service.audit(999L, true, "资料齐全"));
        verify(merchantMapper, never()).update(any(), any());
    }

    // ---------------------------------------------------------------- 契约

    @Test
    @DisplayName("X-1 配置注入同源：注入 0.08 后生效值用 0.08（不是硬编码 0.10）")
    void effectiveRateComesFromInjectedConfig() {
        ReflectionTestUtils.setField(service, "commissionRate", new BigDecimal("0.08"));

        AdminMerchantService.AdminMerchantDetail detail = service.detail(MERCHANT_ID);

        assertEquals(0, detail.effectiveCommissionRate().compareTo(new BigDecimal("0.08")),
                () -> "生效值应取注入配置：" + detail.effectiveCommissionRate());
    }

    @Test
    @DisplayName("X-2 字段集合与顺序：21 个组件，两个费率相邻且后者是生效值")
    void detailRecordHasExpectedComponents() {
        List<String> components = Arrays.stream(
                        AdminMerchantService.AdminMerchantDetail.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();

        assertEquals(List.of("id", "name", "category", "address", "phone", "businessHours", "status",
                "openStatus", "rating", "createdAt", "commissionRate", "effectiveCommissionRate",
                "productCount", "onShelfCount", "staffCount", "couponTemplateCount", "paidOrderCount",
                "verifiedOrderCount", "gmv", "pendingSettlementAmount", "pendingSettlementCount"), components);
        assertEquals(21, components.size());
        assertEquals("effectiveCommissionRate", components.get(components.indexOf("commissionRate") + 1),
                "commissionRate 之后必须紧跟生效值");
    }

    @Test
    @DisplayName("X-3 6 组统计入参一致：全部传同一个 merchantId=5")
    void detailQueriesAllStatsWithSameMerchantId() {
        service.detail(MERCHANT_ID);

        verify(adminMerchantMapper, times(1)).selectProductStats(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).countStaff(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).countCouponTemplates(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).selectOrderStats(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).countVerifications(MERCHANT_ID);
        verify(adminMerchantMapper, times(1)).selectPendingSettlement(MERCHANT_ID);
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<Merchant, ?, ?> captureUpdateWrapper() {
        ArgumentCaptor<Wrapper<Merchant>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private static AbstractWrapper<Merchant, ?, ?> detailOf(Wrapper<Merchant> wrapper) {
        return (AbstractWrapper<Merchant, ?, ?>) wrapper;
    }

    /**
     * 把 {@code SET col=#{...MPGENVALn}} 解析成 列名 → 绑定值，避免依赖列的顺序。
     */
    private static Map<String, Object> setValues(AbstractWrapper<Merchant, ?, ?> wrapper) {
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
    private static Map<String, Object> paramsOf(AbstractWrapper<Merchant, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static boolean hasCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static Merchant merchant(BigDecimal commissionRate) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setName(NAME);
        merchant.setCategory("美食");
        merchant.setAddress("中山路1号");
        merchant.setPhone("13800000000");
        merchant.setBusinessHours("10:00-22:00");
        merchant.setStatus(1);
        merchant.setOpenStatus(1);
        merchant.setRating(new BigDecimal("4.5"));
        merchant.setCommissionRate(commissionRate);
        merchant.setCreatedAt(CREATED_AT);
        return merchant;
    }

    private static Merchant pendingMerchant() {
        Merchant merchant = merchant(null);
        merchant.setAuditStatus(Merchant.AUDIT_PENDING);
        return merchant;
    }

    private static Merchant auditedMerchant(int auditStatus, String auditRemark) {
        Merchant merchant = merchant(null);
        merchant.setAuditStatus(auditStatus);
        merchant.setAuditRemark(auditRemark);
        merchant.setAuditAt(LocalDateTime.of(2026, 12, 9, 10, 0));
        return merchant;
    }

    private static AdminMerchantStats productStats(Long productCount, Long onShelfCount) {
        AdminMerchantStats stats = new AdminMerchantStats();
        stats.setProductCount(productCount);
        stats.setOnShelfCount(onShelfCount);
        return stats;
    }

    private static AdminMerchantStats staffStats(Long staffCount) {
        AdminMerchantStats stats = new AdminMerchantStats();
        stats.setStaffCount(staffCount);
        return stats;
    }

    private static AdminMerchantStats couponStats(Long couponTemplateCount) {
        AdminMerchantStats stats = new AdminMerchantStats();
        stats.setCouponTemplateCount(couponTemplateCount);
        return stats;
    }

    private static AdminMerchantStats orderStats(Long paidOrderCount, BigDecimal gmv) {
        AdminMerchantStats stats = new AdminMerchantStats();
        stats.setPaidOrderCount(paidOrderCount);
        stats.setGmv(gmv);
        return stats;
    }

    private static AdminMerchantStats verificationStats(Long verifiedOrderCount) {
        AdminMerchantStats stats = new AdminMerchantStats();
        stats.setVerifiedOrderCount(verifiedOrderCount);
        return stats;
    }

    private static AdminMerchantStats settlementStats(BigDecimal pendingSettlementAmount,
                                                      Long pendingSettlementCount) {
        AdminMerchantStats stats = new AdminMerchantStats();
        stats.setPendingSettlementAmount(pendingSettlementAmount);
        stats.setPendingSettlementCount(pendingSettlementCount);
        return stats;
    }

    private static Stream<Arguments> inactiveMerchantStates() {
        return Stream.of(
                Arguments.of(0, 1),
                Arguments.of(1, 0),
                Arguments.of(1, 2));
    }

    private static Stream<Arguments> outOfRangeConfigRates() {
        return Stream.of(
                Arguments.of(new BigDecimal("-0.01")),
                Arguments.of(new BigDecimal("1.01")));
    }

    private static Stream<Arguments> boundaryConfigRates() {
        return Stream.of(
                Arguments.of(BigDecimal.ZERO),
                Arguments.of(BigDecimal.ONE));
    }

    private static Stream<Arguments> boundaryRates() {
        return Stream.of(
                Arguments.of(BigDecimal.ZERO, new BigDecimal("0.0000")),
                Arguments.of(BigDecimal.ONE, new BigDecimal("1.0000")));
    }

    private static Stream<Arguments> normalizationCases() {
        return Stream.of(
                Arguments.of(new BigDecimal("0.1"), new BigDecimal("0.1000")),
                Arguments.of(new BigDecimal("0.10"), new BigDecimal("0.1000")),
                Arguments.of(new BigDecimal("1E-2"), new BigDecimal("0.0100")));
    }
}
