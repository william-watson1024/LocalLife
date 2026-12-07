package com.locallife.admin.service;

import com.locallife.admin.mapper.AdminDashboardMapper;
import com.locallife.admin.model.AdminDailyStat;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 管理端看板的趋势统计：最近 N 天按日期连续输出支付/核销/退款。
 * <p>
 * 支付、核销、退款各一条 GROUP BY 查询，范围统一为 {@code [今天-days+1, 明天)}；
 * 不在 Java 里按天回查，避免 N+1。缺失日期补 0，同一天只有支付没有核销时核销字段补 0。
 * 只返回趋势点，累计/今日口径与窗口校验仍在 {@link AdminDashboardService}。
 */
@Service
@RequiredArgsConstructor
public class AdminDashboardTrendService {

    private final AdminDashboardMapper dashboardMapper;

    /** 最近 {@code days} 天（含今天）的趋势点，按日期升序，缺失日期补 0。 */
    public List<AdminDashboardService.TrendPoint> trend(int days, LocalDate today) {
        LocalDate start = today.minusDays(days - 1L);
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = today.plusDays(1).atStartOfDay();

        Map<LocalDate, AdminDailyStat> paid =
                byDate(dashboardMapper.selectPaidTrend(from, to));
        Map<LocalDate, AdminDailyStat> verified =
                byDate(dashboardMapper.selectVerificationTrend(from, to));
        Map<LocalDate, AdminDailyStat> refund =
                byDate(dashboardMapper.selectRefundTrend(from, to));

        List<AdminDashboardService.TrendPoint> points = new ArrayList<>(days);
        for (LocalDate date = start; !date.isAfter(today); date = date.plusDays(1)) {
            AdminDailyStat p = paid.get(date);
            AdminDailyStat v = verified.get(date);
            AdminDailyStat r = refund.get(date);
            points.add(new AdminDashboardService.TrendPoint(
                    date,
                    p == null ? BigDecimal.ZERO : amountOrZero(p.getGmv()),
                    p == null ? 0L : countOrZero(p.getPaidOrders()),
                    v == null ? 0L : countOrZero(v.getVerifiedOrders()),
                    v == null ? BigDecimal.ZERO : amountOrZero(v.getVerifiedAmount()),
                    r == null ? BigDecimal.ZERO : amountOrZero(r.getRefundAmount())));
        }
        return points;
    }

    private Map<LocalDate, AdminDailyStat> byDate(List<AdminDailyStat> rows) {
        return rows.stream()
                .filter(row -> row.getStatDate() != null)
                .collect(Collectors.toMap(AdminDailyStat::getStatDate, row -> row, (a, b) -> a));
    }

    private static long countOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal amountOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
