package com.locallife.settlement.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.readmodel.MerchantVerificationDaily;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import com.locallife.settlement.support.SettlementCommissionRates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 结算生成样例：抽佣金额、跳过规则、重复键兜底。
 * <p>
 * 这是「平台该给商家结多少钱」的唯一计算口径，金额四舍五入错一分，对账就要人工补。
 */
class MerchantSettlementServiceTest {

    private static final LocalDate PERIOD = LocalDate.of(2026, 12, 7);

    private MerchantSettlementMapper settlementMapper;
    private MerchantVerificationMapper verificationMapper;
    private MerchantMapper merchantMapper;
    private SettlementCommissionRates commissionRates;
    private MerchantSettlementService service;

    @BeforeEach
    void setUp() {
        settlementMapper = mock(MerchantSettlementMapper.class);
        verificationMapper = mock(MerchantVerificationMapper.class);
        merchantMapper = mock(MerchantMapper.class);
        commissionRates = new SettlementCommissionRates(merchantMapper);
        ReflectionTestUtils.setField(commissionRates, "commissionRate", new BigDecimal("0.10"));
        service = new MerchantSettlementService(settlementMapper, verificationMapper, commissionRates);
    }

    private static MerchantVerificationDaily daily(long merchantId, long count, String gross) {
        MerchantVerificationDaily daily = new MerchantVerificationDaily();
        daily.setMerchantId(merchantId);
        daily.setOrderCount(count);
        daily.setGrossAmount(new BigDecimal(gross));
        return daily;
    }

    @Test
    void nullPeriodRejected() {
        BizException e = assertThrows(BizException.class, () -> service.generateFor(null));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), e.getCode());
    }

    @Test
    @DisplayName("当天没有已核销订单：不生成空账单")
    void noVerificationsGeneratesNothing() {
        when(verificationMapper.selectDailyAggregate(any(), any())).thenReturn(List.of());

        MerchantSettlementService.GenerateResult result = service.generateFor(PERIOD);

        assertEquals(0, result.generated());
        assertEquals(0, result.skipped());
        verify(settlementMapper, never()).insert(any(MerchantSettlement.class));
    }

    @Test
    @DisplayName("commission = gross × rate，HALF_UP 保留 2 位；net = gross − commission")
    void commissionIsGrossTimesRateHalfUp() {
        stubAggregates(daily(1L, 3, "100.05"));
        when(settlementMapper.selectExistingMerchantIds(PERIOD)).thenReturn(List.of());

        MerchantSettlementService.GenerateResult result = service.generateFor(PERIOD);

        assertEquals(1, result.generated());
        MerchantSettlement row = capturedInsert();
        assertEquals(1L, row.getMerchantId().longValue());
        assertEquals(PERIOD, row.getPeriodDate());
        assertEquals(3, row.getOrderCount().intValue());
        assertEquals(new BigDecimal("100.05"), row.getGrossAmount());
        assertEquals(new BigDecimal("0.1000"), row.getCommissionRate());
        // 100.05 × 0.1 = 10.005 → 10.01
        assertEquals(new BigDecimal("10.01"), row.getCommissionAmount());
        assertEquals(new BigDecimal("90.04"), row.getNetAmount());
        assertEquals(MerchantSettlement.STATUS_UNPAID, row.getStatus().intValue());
    }

    @Test
    @DisplayName("已存在账单的商家跳过，不覆盖已打款数据")
    void existingMerchantSkipped() {
        stubAggregates(daily(1L, 2, "50.00"), daily(2L, 1, "30.00"));
        when(settlementMapper.selectExistingMerchantIds(PERIOD)).thenReturn(List.of(1L));

        MerchantSettlementService.GenerateResult result = service.generateFor(PERIOD);

        assertEquals(1, result.generated());
        assertEquals(1, result.skipped());
        assertEquals(2L, capturedInsert().getMerchantId().longValue());
    }

    @Test
    @DisplayName("0 笔核销的聚合行不生成账单")
    void zeroCountSkipped() {
        stubAggregates(daily(1L, 0, "0"));
        when(settlementMapper.selectExistingMerchantIds(PERIOD)).thenReturn(List.of());

        MerchantSettlementService.GenerateResult result = service.generateFor(PERIOD);

        assertEquals(0, result.generated());
        assertEquals(1, result.skipped());
        verify(settlementMapper, never()).insert(any(MerchantSettlement.class));
    }

    @Test
    @DisplayName("并发下唯一键冲突按跳过处理，不能把整轮任务打断")
    void duplicateKeyCountsAsSkipped() {
        stubAggregates(daily(1L, 1, "10.00"));
        when(settlementMapper.selectExistingMerchantIds(PERIOD)).thenReturn(List.of());
        when(settlementMapper.insert(any(MerchantSettlement.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        MerchantSettlementService.GenerateResult result = service.generateFor(PERIOD);

        assertEquals(0, result.generated());
        assertEquals(1, result.skipped());
    }

    @Test
    @DisplayName("单店覆盖费率参与抽佣，账单落库的费率就是实际使用值")
    void storeOverrideRateUsed() {
        Merchant merchant = new Merchant();
        merchant.setId(1L);
        merchant.setCommissionRate(new BigDecimal("0.2"));
        when(merchantMapper.selectCommissionRates(anyCollection())).thenReturn(List.of(merchant));
        stubAggregates(daily(1L, 1, "100.00"));
        when(settlementMapper.selectExistingMerchantIds(PERIOD)).thenReturn(List.of());

        service.generateFor(PERIOD);

        MerchantSettlement row = capturedInsert();
        assertEquals(new BigDecimal("0.2000"), row.getCommissionRate());
        assertEquals(new BigDecimal("20.00"), row.getCommissionAmount());
        assertEquals(new BigDecimal("80.00"), row.getNetAmount());
    }

    @Test
    void aggregationRangeIsWholePeriodDay() {
        when(verificationMapper.selectDailyAggregate(any(), any())).thenReturn(List.of());
        service.generateFor(PERIOD);
        verify(verificationMapper).selectDailyAggregate(
                PERIOD.atStartOfDay(), PERIOD.plusDays(1).atStartOfDay());
    }

    private void stubAggregates(MerchantVerificationDaily... rows) {
        when(verificationMapper.selectDailyAggregate(any(), any())).thenReturn(List.of(rows));
    }

    private MerchantSettlement capturedInsert() {
        ArgumentCaptor<MerchantSettlement> captor = ArgumentCaptor.forClass(MerchantSettlement.class);
        verify(settlementMapper).insert(captor.capture());
        return captor.getValue();
    }
}
