package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.support.PageResults;
import com.locallife.order.readmodel.MerchantVerificationDaily;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.entity.MerchantSettlementSummary;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商户侧的结算账单查询：本店账单分页与汇总统计卡（只读）。
 * <p>
 * 数据口径固定为**已核销**订单归集出来的账单：列表只读 {@code merchant_settlement}；
 * 汇总里的「本月核销」直接查 {@code merchant_verification} 当月累计，和账单是否已经生成无关。
 * 生成（写）与打款状态记录在 {@link MerchantSettlementService} / {@link SettlementPayoutService}，
 * 平台侧查询在 {@link AdminSettlementQueryService}，这里只管商户自己的查看。
 */
@Service
@RequiredArgsConstructor
public class MerchantSettlementQueryService {

    private final MerchantSettlementMapper settlementMapper;
    private final MerchantVerificationMapper verificationMapper;

    /** 商户侧账单行：只暴露本店展示需要的字段。 */
    public record SettlementRow(
            LocalDate periodDate,
            Integer orderCount,
            BigDecimal grossAmount,
            BigDecimal commissionRate,
            BigDecimal commissionAmount,
            BigDecimal netAmount,
            Integer status,
            LocalDateTime paidAt) {}

    /** 结算页顶部统计卡：待打款/已打款按应结金额汇总，另附本月已核销的量。 */
    public record Summary(
            BigDecimal pendingAmount,
            long pendingCount,
            BigDecimal paidAmount,
            long paidCount,
            long monthVerifiedCount,
            BigDecimal monthVerifiedAmount) {}

    /**
     * 本店结算账单分页：status 为空表示全部，按结算日倒序、id 倒序兜住同一天。
     * merchantId 只由调用方从商户上下文取，不接受前端传参。
     */
    public PageResult<SettlementRow> merchantList(Long merchantId, Integer status,
                                                  PageQuery query) {
        requireStatus(status);
        IPage<MerchantSettlement> result = settlementMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<MerchantSettlement>()
                        .eq(MerchantSettlement::getMerchantId, merchantId)
                        .eq(status != null, MerchantSettlement::getStatus, status)
                        .orderByDesc(MerchantSettlement::getPeriodDate)
                        .orderByDesc(MerchantSettlement::getId));

        return PageResults.map(result, this::toRow);
    }

    /**
     * 本店结算汇总。
     * <p>
     * 「待打款 / 已打款」是账单的应结金额（net_amount），不是核销流水金额；
     * 「本月核销」直接查核销读模型当月累计，和账单是否已经生成无关。
     */
    public Summary summary(Long merchantId) {
        MerchantSettlementSummary sum = settlementMapper.selectMerchantSummary(merchantId);
        LocalDateTime monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        MerchantVerificationDaily month = verificationMapper.selectTotalsSince(merchantId, monthStart);

        return new Summary(
                amountOrZero(sum == null ? null : sum.getPendingAmount()),
                countOrZero(sum == null ? null : sum.getPendingCount()),
                amountOrZero(sum == null ? null : sum.getPaidAmount()),
                countOrZero(sum == null ? null : sum.getPaidCount()),
                month == null ? 0L : countOrZero(month.getOrderCount()),
                month == null ? BigDecimal.ZERO : amountOrZero(month.getGrossAmount()));
    }

    private SettlementRow toRow(MerchantSettlement row) {
        return new SettlementRow(
                row.getPeriodDate(),
                row.getOrderCount(),
                row.getGrossAmount(),
                row.getCommissionRate(),
                row.getCommissionAmount(),
                row.getNetAmount(),
                row.getStatus(),
                row.getPaidAt());
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != MerchantSettlement.STATUS_UNPAID
                && status != MerchantSettlement.STATUS_PAID) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
    }

    private static long countOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal amountOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
