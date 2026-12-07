package com.locallife.merchant.service;

import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.order.readmodel.MerchantVerificationSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商家经营数据（核销口径）的统计卡：今日 / 近 7 天 / 累计。
 * <p>
 * 所有统计只读 {@code merchant_verification}：{@code orders} 按 user_id 分片，
 * 按 merchant_id 查全量订单/账本会广播 64 张分片表，而这份读模型正好按 merchant_id 组织，
 * 是商家维度唯一的单表查询入口。因此本期只提供核销流水与营收统计，不提供全量订单列表。
 * <p>
 * 读模型由核销事务提交后写入，正常同步完成；写失败或进程中断时由对账任务补偿，
 * 极端情况下本页数据会比账本晚一段时间（补偿 tick 默认 30 秒，进程重启则等启动扫描）。
 * <p>
 * 金额口径：核销时快照的实付金额 {@code pay_amount}，不做退款扣减——
 * 读模型只记录「已核销」这一事实，退款属于另一条链路。
 * <p>
 * 核销明细列表在 {@link MerchantVerificationQueryService}，与聚合统计分开。
 */
@Service
@RequiredArgsConstructor
public class MerchantDashboardService {

    private final MerchantVerificationMapper verificationMapper;

    /** 三组统计卡的数据，金额单位元。 */
    public record Overview(
            long todayCount,
            BigDecimal todayAmount,
            long weekCount,
            BigDecimal weekAmount,
            long totalCount,
            BigDecimal totalAmount) {
    }

    /**
     * 今日 / 近 7 天 / 累计。近 7 天含今天，从 6 天前的 00:00 起。
     * <p>
     * 读模型同步可能有延迟：刚核销的一笔在极少数补偿场景下会晚一点出现在这里。
     */
    public Overview overview(Long merchantId) {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime weekStart = todayStart.minusDays(6);

        MerchantVerificationSummary summary =
                verificationMapper.selectOverview(merchantId, todayStart, weekStart);
        if (summary == null) {
            // 聚合查询正常一定有一行；兜底成 0，避免驱动/映射异常时接口 500
            return new Overview(0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO);
        }
        return new Overview(
                countOrZero(summary.getTodayCount()),
                amountOrZero(summary.getTodayAmount()),
                countOrZero(summary.getWeekCount()),
                amountOrZero(summary.getWeekAmount()),
                countOrZero(summary.getTotalCount()),
                amountOrZero(summary.getTotalAmount()));
    }

    /** 计数列：聚合结果可能为 null，统一按 0 处理。 */
    private static long countOrZero(Long count) {
        return count == null ? 0L : count;
    }

    /** 金额列：聚合结果可能为 null，统一按 0 处理，保留库内精度。 */
    private static BigDecimal amountOrZero(BigDecimal amount) {
        return amount == null ? BigDecimal.ZERO : amount;
    }
}
