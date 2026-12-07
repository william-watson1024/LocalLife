package com.locallife.admin.service;

import com.locallife.admin.mapper.AdminDashboardMapper;
import com.locallife.admin.model.AdminDashboardStats;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 管理端首页看板（只读）。
 * <p>
 * 数据源固定为默认库的两份读模型和几张单表，<b>不扫按 user_id 分片的 {@code orders}</b>：
 * <ul>
 *   <li>{@code merchant_order}：GMV、支付/退款单与金额、待人工退款；</li>
 *   <li>{@code merchant_verification}：核销笔数与金额；</li>
 *   <li>{@code merchant} / {@code user}：平台商家、用户累计数；</li>
 *   <li>{@code merchant_settlement} / {@code coupon_task_fail} / {@code recon_diff}：待办数。</li>
 * </ul>
 * 本服务只做窗口校验与累计/今日两块聚合的组装；趋势在 {@link AdminDashboardTrendService}，
 * 最近订单在 {@link AdminRecentOrderService}，各自一条查询路径。
 * <p>
 * {@code totals} 是平台累计口径（不随 {@code days} 变化）；{@code today} 是自然日口径；
 * {@code days} 只决定 {@code trend} 的窗口。读模型由业务事务提交后同步写入，
 * 极端情况下（写失败、进程中断）本页数据可能比权威账本稍晚，由补偿任务追平。
 */
@Service
@RequiredArgsConstructor
public class AdminDashboardService {

    /** 趋势窗口只开放 7/30 天，避免任意大范围拖慢聚合 */
    private static final Set<Integer> ALLOWED_DAYS = Set.of(7, 30);
    private static final int DEFAULT_DAYS = 7;

    private final AdminDashboardMapper dashboardMapper;
    private final AdminDashboardTrendService trendService;
    private final AdminRecentOrderService recentOrderService;

    /** 首页四块数据：累计、今日、趋势、最近订单。 */
    public record Dashboard(
            Totals totals,
            Today today,
            List<TrendPoint> trend,
            List<RecentOrder> recentOrders) {}

    /**
     * 平台累计口径：GMV/订单/退款来自 {@code merchant_order}，核销来自 {@code merchant_verification}，
     * 商家与用户是总数（含停用/停业/管理员），待办是当前快照。
     */
    public record Totals(
            BigDecimal gmv,
            long paidOrders,
            long verifiedOrders,
            BigDecimal verifiedAmount,
            long refundOrders,
            BigDecimal refundAmount,
            long merchants,
            long users,
            BigDecimal pendingSettlementAmount,
            long pendingSettlementCount,
            long pendingRefundCount,
            long pendingCouponFailCount,
            long pendingReconCount) {}

    /** 今日自然日口径；核销金额不在今日卡片展示，只看笔数。 */
    public record Today(
            BigDecimal gmv,
            long paidOrders,
            long verifiedOrders,
            BigDecimal refundAmount) {}

    /** 趋势中的一天；date 用 yyyy-MM-dd，缺失日期补 0。 */
    public record TrendPoint(
            LocalDate date,
            BigDecimal gmv,
            long paidOrders,
            long verifiedOrders,
            BigDecimal verifiedAmount,
            BigDecimal refundAmount) {}

    /** 最近订单：商家名批量回填；商家被删时为 null，前端回退「商家 #id」。 */
    public record RecentOrder(
            String orderNo,
            String merchantName,
            String productTitle,
            BigDecimal payAmount,
            Integer orderStatus,
            Integer refundStatus,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt) {}

    /**
     * 看板聚合。
     *
     * @param days 趋势天数，只允许 7 或 30，默认 7
     */
    public Dashboard dashboard(Integer days) {
        int window = days == null ? DEFAULT_DAYS : days;
        if (!ALLOWED_DAYS.contains(window)) {
            throw new BizException(ResultCode.PARAM_ERROR, "days 只支持 7 或 30");
        }

        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime tomorrow = today.plusDays(1).atStartOfDay();

        AdminDashboardStats order = orEmpty(
                dashboardMapper.selectOrderStats(todayStart, tomorrow));
        AdminDashboardStats verification = orEmpty(
                dashboardMapper.selectVerificationStats(todayStart, tomorrow));
        AdminDashboardStats settlement = orEmpty(dashboardMapper.selectPendingSettlement());

        Totals totals = new Totals(
                amountOrZero(order.getGmv()),
                countOrZero(order.getPaidOrders()),
                countOrZero(verification.getVerifiedOrders()),
                amountOrZero(verification.getVerifiedAmount()),
                countOrZero(order.getRefundOrders()),
                amountOrZero(order.getRefundAmount()),
                dashboardMapper.countMerchants(),
                dashboardMapper.countUsers(),
                amountOrZero(settlement.getPendingSettlementAmount()),
                countOrZero(settlement.getPendingSettlementCount()),
                countOrZero(order.getPendingRefundCount()),
                dashboardMapper.countPendingCouponFails(),
                dashboardMapper.countPendingReconDiffs());

        Today todayStats = new Today(
                amountOrZero(order.getTodayGmv()),
                countOrZero(order.getTodayPaidOrders()),
                countOrZero(verification.getTodayVerifiedOrders()),
                amountOrZero(order.getTodayRefundAmount()));

        return new Dashboard(totals, todayStats, trendService.trend(window, today),
                recentOrderService.recent());
    }

    private static AdminDashboardStats orEmpty(AdminDashboardStats stats) {
        return stats == null ? new AdminDashboardStats() : stats;
    }

    private static long countOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal amountOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
