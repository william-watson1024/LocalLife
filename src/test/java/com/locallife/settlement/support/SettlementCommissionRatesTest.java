package com.locallife.settlement.support;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 佣金率策略样例：全局配置兜底、单店覆盖、越界值直接拒绝。
 * <p>
 * 费率错一位，账单金额就错一片；这里锁住 4 位小数归一和 0-1 边界。
 */
class SettlementCommissionRatesTest {

    private final MerchantMapper merchantMapper = mock(MerchantMapper.class);
    private final SettlementCommissionRates rates = new SettlementCommissionRates(merchantMapper);

    private void globalRate(String value) {
        ReflectionTestUtils.setField(rates, "commissionRate", value == null ? null : new BigDecimal(value));
    }

    @Test
    void globalRateIsScaledToFourDecimals() {
        globalRate("0.1");
        assertEquals(new BigDecimal("0.1000"), rates.globalRate());
    }

    @Test
    @DisplayName("第 5 位小数按 HALF_UP 进位，和落库 DECIMAL(5,4) 一致")
    void globalRateRoundsHalfUp() {
        globalRate("0.12345");
        assertEquals(new BigDecimal("0.1235"), rates.globalRate());
        globalRate("0.12344");
        assertEquals(new BigDecimal("0.1234"), rates.globalRate());
    }

    @Test
    void globalRateBoundaries() {
        globalRate("0");
        assertEquals(new BigDecimal("0.0000"), rates.globalRate());
        globalRate("1");
        assertEquals(new BigDecimal("1.0000"), rates.globalRate());
    }

    @Test
    void missingGlobalRateRejected() {
        globalRate(null);
        BizException e = assertThrows(BizException.class, rates::globalRate);
        assertEquals(ResultCode.BIZ_ERROR.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("settlement.commission-rate"));
    }

    @Test
    void negativeGlobalRateRejected() {
        globalRate("-0.01");
        assertThrows(BizException.class, rates::globalRate);
    }

    @Test
    void aboveOneGlobalRateRejected() {
        globalRate("1.0001");
        assertThrows(BizException.class, rates::globalRate);
    }

    @Test
    @DisplayName("单店覆盖值优先于全局，并归一到 4 位小数")
    void storeOverrideWins() {
        Merchant merchant = merchant(5L, "0.2");
        when(merchantMapper.selectCommissionRates(Set.of(5L))).thenReturn(List.of(merchant));

        Map<Long, BigDecimal> overrides = rates.overrides(Set.of(5L));

        assertEquals(new BigDecimal("0.2000"), rates.resolve(5L, new BigDecimal("0.1000"), overrides));
    }

    @Test
    @DisplayName("没有覆盖的商家回落到全局费率")
    void noOverrideFallsBackToGlobal() {
        when(merchantMapper.selectCommissionRates(anyCollection())).thenReturn(List.of());

        Map<Long, BigDecimal> overrides = rates.overrides(Set.of(5L, 6L));

        assertEquals(new BigDecimal("0.1000"), rates.resolve(5L, new BigDecimal("0.1000"), overrides));
        assertEquals(new BigDecimal("0.1000"), rates.resolve(null, new BigDecimal("0.1000"), overrides));
    }

    @Test
    @DisplayName("覆盖值为空的行被过滤，不生成 map 条目")
    void nullOverrideRowsAreFiltered() {
        Merchant noRate = merchant(1L, null);
        Merchant withRate = merchant(2L, "0.15");
        when(merchantMapper.selectCommissionRates(Set.of(1L, 2L))).thenReturn(List.of(noRate, withRate));

        Map<Long, BigDecimal> overrides = rates.overrides(Set.of(1L, 2L));

        assertFalse(overrides.containsKey(1L));
        assertEquals(new BigDecimal("0.15"), overrides.get(2L));
    }

    @Test
    void emptyMerchantIdsSkipQuery() {
        assertTrue(rates.overrides(Set.of()).isEmpty());
        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("覆盖值越界说明绕过了接口校验，直接报错而不是静默回落")
    void outOfRangeOverrideRejected() {
        BizException e = assertThrows(BizException.class,
                () -> rates.resolve(7L, new BigDecimal("0.1000"), Map.of(7L, new BigDecimal("1.5"))));
        assertEquals(ResultCode.BIZ_ERROR.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("#7"));
    }

    @Test
    void overrideRoundsHalfUp() {
        assertEquals(new BigDecimal("0.1235"),
                rates.resolve(7L, new BigDecimal("0.1000"), Map.of(7L, new BigDecimal("0.12345"))));
    }

    @Test
    @DisplayName("空 ids 不查库，避免拼出 IN ()")
    void overridesNeverQueryEmptyIds() {
        rates.overrides(Set.of());
        verify(merchantMapper, never()).selectCommissionRates(anyCollection());
    }

    private static Merchant merchant(Long id, String rate) {
        Merchant merchant = new Merchant();
        merchant.setId(id);
        merchant.setCommissionRate(rate == null ? null : new BigDecimal(rate));
        return merchant;
    }
}
