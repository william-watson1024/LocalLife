package com.locallife.settlement.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.readmodel.MerchantVerificationDaily;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import com.locallife.settlement.support.SettlementCommissionRates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商家结算账单的生成：按核销日归集、抽佣、落库（只记账，不做真实分账/打款）。
 * <p>
 * 数据口径固定为**已核销**订单：只读 {@code merchant_verification}（按 merchant_id 组织的
 * 核销读模型），按 {@code verified_at} 的日期把当天各商家的 COUNT/SUM(pay_amount) 归集成一条账单：
 * <ul>
 *   <li>order_count = 当天核销笔数；gross_amount = 当天核销实付金额合计；</li>
 *   <li>commission_amount = gross_amount × commission_rate，HALF_UP 保留 2 位；</li>
 *   <li>net_amount = gross_amount − commission_amount，即平台应结给商家的金额。</li>
 * </ul>
 * 佣金率策略（单店覆盖 / 全局配置）在 {@link SettlementCommissionRates}；
 * 平台与商户的查询在 {@code AdminSettlementQueryService} / {@code MerchantSettlementQueryService}，
 * 打款状态记录在 {@link SettlementPayoutService}。
 * <p>
 * 同一 {@code (merchant_id, period_date)} 唯一，已存在（尤其是已打款）的账单不会被重跑覆盖；
 * 历史核销只能由管理员按日期手动补生成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MerchantSettlementService {

    private static final int AMOUNT_SCALE = 2;

    private final MerchantSettlementMapper settlementMapper;
    private final MerchantVerificationMapper verificationMapper;
    private final SettlementCommissionRates commissionRates;

    /** 生成结果：本次新生成 / 因已存在而跳过的商家账单数。 */
    public record GenerateResult(LocalDate periodDate, int generated, int skipped) {}

    /**
     * 生成指定结算日的账单。
     * <p>
     * 只归集当天有核销记录的商家：{@code order_count = 0} 的商家不会出现在聚合结果里，
     * 自然跳过。已存在账单的商家一律跳过，不覆盖任何已有行（已打款的也不动）；
     * 并发下两个实例同时插入时靠唯一键兜底，后到的按 DuplicateKeyException 跳过。
     * <p>
     * 费率按商家决定：单店 {@code merchant.commission_rate} 非空时覆盖全局
     * {@code settlement.commission-rate}。本次会生成账单的商家一次批量取费率（一条 IN 查询），
     * 不逐店回表；账单落库的 {@code commission_rate} 就是该店这次实际使用的费率。
     */
    public GenerateResult generateFor(LocalDate periodDate) {
        if (periodDate == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择结算日期");
        }
        BigDecimal globalRate = commissionRates.globalRate();

        LocalDateTime from = periodDate.atStartOfDay();
        LocalDateTime to = periodDate.plusDays(1).atStartOfDay();
        List<MerchantVerificationDaily> aggregates = verificationMapper.selectDailyAggregate(from, to);
        if (aggregates.isEmpty()) {
            log.info("[结算] period={} 没有已核销订单，不生成账单", periodDate);
            return new GenerateResult(periodDate, 0, 0);
        }

        Set<Long> existing = new HashSet<>(settlementMapper.selectExistingMerchantIds(periodDate));

        // 只为「这次真会插入账单」的商家取费率：已存在账单、0 笔核销的店不需要查
        Set<Long> billableIds = aggregates.stream()
                .filter(aggregate -> countOrZero(aggregate.getOrderCount()) > 0)
                .map(MerchantVerificationDaily::getMerchantId)
                .filter(Objects::nonNull)
                .filter(merchantId -> !existing.contains(merchantId))
                .collect(Collectors.toSet());
        Map<Long, BigDecimal> overrides = commissionRates.overrides(billableIds);

        int generated = 0;
        int skipped = 0;
        for (MerchantVerificationDaily aggregate : aggregates) {
            long orderCount = countOrZero(aggregate.getOrderCount());
            if (orderCount <= 0) {
                // GROUP BY 不会产生 0 笔，防御性处理：没有核销的商家不生成空账单
                skipped++;
                continue;
            }
            if (existing.contains(aggregate.getMerchantId())) {
                skipped++;
                continue;
            }

            BigDecimal rate = commissionRates.resolve(aggregate.getMerchantId(), globalRate, overrides);
            MerchantSettlement row = build(periodDate, aggregate, orderCount, rate);
            try {
                settlementMapper.insert(row);
                existing.add(aggregate.getMerchantId());
                generated++;
            } catch (DuplicateKeyException e) {
                // 另一个实例或手动补账刚好先生成了同一条：按跳过处理，不覆盖
                skipped++;
            }
        }

        log.info("[结算] period={} 商家={} 生成={} 跳过={} 全局费率={} 单店覆盖={}",
                periodDate, aggregates.size(), generated, skipped, globalRate, overrides.size());
        return new GenerateResult(periodDate, generated, skipped);
    }

    private MerchantSettlement build(LocalDate periodDate, MerchantVerificationDaily aggregate,
                                     long orderCount, BigDecimal rate) {
        BigDecimal gross = amountOrZero(aggregate.getGrossAmount()).setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        BigDecimal commission = gross.multiply(rate).setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        MerchantSettlement row = new MerchantSettlement();
        row.setMerchantId(aggregate.getMerchantId());
        row.setPeriodDate(periodDate);
        row.setOrderCount((int) orderCount);
        row.setGrossAmount(gross);
        row.setCommissionRate(rate);
        row.setCommissionAmount(commission);
        row.setNetAmount(gross.subtract(commission));
        row.setStatus(MerchantSettlement.STATUS_UNPAID);
        return row;
    }

    private static long countOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal amountOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
