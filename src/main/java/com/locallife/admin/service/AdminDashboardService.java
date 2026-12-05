package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.admin.mapper.AdminDashboardMapper;
import com.locallife.admin.model.AdminDailyStat;
import com.locallife.admin.model.AdminDashboardStats;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 管理端首页看板（只读）。
 * <p>
 * 数据源固定为默认库的两份读模型和几张单表，<b>不扫按 user_id 分片的 {@code orders}</b>：
 * <ul>
 *   <li>{@code merchant_order}：GMV、支付/退款单与金额、待人工退款、最近订单；</li>
 *   <li>{@code merchant_verification}：核销笔数与金额；</li>
 *   <li>{@code merchant} / {@code user}：平台商家、用户累计数；</li>
 *   <li>{@code merchant_settlement} / {@code coupon_task_fail} / {@code recon_diff}：待办数；</li>
 * </ul>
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
    private static final int RECENT_ORDER_LIMIT = 5;

    private final AdminDashboardMapper dashboardMapper;
    private final MerchantOrderMapper merchantOrderMapper;
    private final MerchantMapper merchantMapper;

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
                nvl(order.getGmv()),
                nvl(order.getPaidOrders()),
                nvl(verification.getVerifiedOrders()),
                nvl(verification.getVerifiedAmount()),
                nvl(order.getRefundOrders()),
                nvl(order.getRefundAmount()),
                dashboardMapper.countMerchants(),
                dashboardMapper.countUsers(),
                nvl(settlement.getPendingSettlementAmount()),
                nvl(settlement.getPendingSettlementCount()),
                nvl(order.getPendingRefundCount()),
                dashboardMapper.countPendingCouponFails(),
                dashboardMapper.countPendingReconDiffs());

        Today todayStats = new Today(
                nvl(order.getTodayGmv()),
                nvl(order.getTodayPaidOrders()),
                nvl(verification.getTodayVerifiedOrders()),
                nvl(order.getTodayRefundAmount()));

        return new Dashboard(totals, todayStats, trend(window, today), recentOrders());
    }

    /**
     * 趋势：最近 {@code days} 天（含今天）按日期连续输出，没有数据的日期补 0。
     * <p>
     * 支付/核销/退款各一条 GROUP BY 查询，范围统一为 {@code [今天-days+1, 明天)}；
     * 不在 Java 里按天回查，避免 N+1。同一天只有支付没有核销时，核销字段补 0。
     */
    private List<TrendPoint> trend(int days, LocalDate today) {
        LocalDate start = today.minusDays(days - 1L);
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = today.plusDays(1).atStartOfDay();

        Map<LocalDate, AdminDailyStat> paid =
                byDate(dashboardMapper.selectPaidTrend(from, to));
        Map<LocalDate, AdminDailyStat> verified =
                byDate(dashboardMapper.selectVerificationTrend(from, to));
        Map<LocalDate, AdminDailyStat> refund =
                byDate(dashboardMapper.selectRefundTrend(from, to));

        List<TrendPoint> points = new ArrayList<>(days);
        for (LocalDate date = start; !date.isAfter(today); date = date.plusDays(1)) {
            AdminDailyStat p = paid.get(date);
            AdminDailyStat v = verified.get(date);
            AdminDailyStat r = refund.get(date);
            points.add(new TrendPoint(
                    date,
                    p == null ? BigDecimal.ZERO : nvl(p.getGmv()),
                    p == null ? 0L : nvl(p.getPaidOrders()),
                    v == null ? 0L : nvl(v.getVerifiedOrders()),
                    v == null ? BigDecimal.ZERO : nvl(v.getVerifiedAmount()),
                    r == null ? BigDecimal.ZERO : nvl(r.getRefundAmount())));
        }
        return points;
    }

    /**
     * 最近 5 笔订单：按 paid_at DESC、order_no DESC，paid_at 为空的历史补偿行排在最后。
     * LIMIT 是静态常量，不拼接外部输入。
     */
    private List<RecentOrder> recentOrders() {
        List<MerchantOrder> rows = merchantOrderMapper.selectList(
                new LambdaQueryWrapper<MerchantOrder>()
                        .orderByDesc(MerchantOrder::getPaidAt)
                        .orderByDesc(MerchantOrder::getOrderNo)
                        .last("LIMIT " + RECENT_ORDER_LIMIT));
        Map<Long, String> names = merchantNames(rows);
        return rows.stream()
                .map(row -> new RecentOrder(
                        row.getOrderNo(),
                        names.get(row.getMerchantId()),
                        row.getProductTitle(),
                        row.getPayAmount(),
                        row.getOrderStatus(),
                        row.getRefundStatus(),
                        row.getPaidAt(),
                        row.getVerifiedAt()))
                .toList();
    }

    /** 一次批量取商家名，避免最近订单逐行回表。 */
    private Map<Long, String> merchantNames(List<MerchantOrder> rows) {
        Set<Long> ids = rows.stream()
                .map(MerchantOrder::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }

    private Map<LocalDate, AdminDailyStat> byDate(List<AdminDailyStat> rows) {
        return rows.stream()
                .filter(row -> row.getStatDate() != null)
                .collect(Collectors.toMap(AdminDailyStat::getStatDate, row -> row, (a, b) -> a));
    }

    private static AdminDashboardStats orEmpty(AdminDashboardStats stats) {
        return stats == null ? new AdminDashboardStats() : stats;
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
