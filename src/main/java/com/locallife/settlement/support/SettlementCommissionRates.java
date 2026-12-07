package com.locallife.settlement.support;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 结算佣金率策略：全局配置兜底 + 单店 {@code merchant.commission_rate} 覆盖。
 * <p>
 * 费率必须是 0-1 的 {@link BigDecimal}，并按 4 位小数落库：计算佣金与账单展示使用同一精度，
 * 避免「显示 12.35% 实际按 12.3456% 算」。单店覆盖值一次 IN 批量查询，不在结算循环里逐店回表；
 * 覆盖值越界说明数据绕过了接口校验（直接改库），直接报错，不静默回落也不截断。
 */
@Component
@RequiredArgsConstructor
public class SettlementCommissionRates {

    private static final int RATE_SCALE = 4;

    private final MerchantMapper merchantMapper;

    /** 全局佣金率配置，默认 10%；生成时按 4 位小数使用并落库。 */
    @Value("${settlement.commission-rate:0.10}")
    private BigDecimal commissionRate;

    /**
     * 本次生成使用的全局费率：必须配置且落在 0-1，按 4 位小数归一。
     *
     * @throws BizException 配置缺失或越界时
     */
    public BigDecimal globalRate() {
        if (commissionRate == null
                || commissionRate.compareTo(BigDecimal.ZERO) < 0
                || commissionRate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "佣金率配置 settlement.commission-rate 必须在 0 到 1 之间");
        }
        return commissionRate.setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 单店佣金率覆盖值：只保留 {@code merchant.commission_rate} 非空的商家。
     * 一次 IN 批量查询，避免结算循环里逐店回表（N+1）。
     */
    public Map<Long, BigDecimal> overrides(Set<Long> merchantIds) {
        if (merchantIds.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectCommissionRates(merchantIds).stream()
                .filter(row -> row.getCommissionRate() != null)
                .collect(Collectors.toMap(Merchant::getId, Merchant::getCommissionRate, (a, b) -> a));
    }

    /**
     * 该商家本次实际使用的佣金率：单店覆盖优先，否则全局配置。
     *
     * @throws BizException 单店覆盖值不在 0-1 时
     */
    public BigDecimal resolve(Long merchantId, BigDecimal globalRate,
                              Map<Long, BigDecimal> overrides) {
        BigDecimal override = merchantId == null ? null : overrides.get(merchantId);
        if (override == null) {
            return globalRate;
        }
        if (override.compareTo(BigDecimal.ZERO) < 0 || override.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "商家 #" + merchantId + " 的佣金率必须在 0 到 1 之间");
        }
        return override.setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }
}
