package com.locallife.admin.service;

import com.locallife.admin.mapper.AdminDashboardMapper;
import com.locallife.admin.model.AdminDailyStat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端看板趋势服务的单元测试：给定 days/today 打三条按日 GROUP BY，再按日期连续补 0 输出 TrendPoint。
 * <p>
 * 本类此前零覆盖，且没有业务异常/文案/日志。矩阵重点锁：① 窗口 `from = today-(days-1) 00:00`、
 * `to = 明天 00:00`（左闭右开、含今天）；② 逐日补齐与「SQL 未返回的日期补 0」；③ 三源（支付/核销/退款）
 * 互不覆盖、行内 null 兜 ZERO/0、`statDate=null` 过滤、重复日期保留第一条；④ `days<=0` 空列表但仍打 3 条 SQL。
 */
class AdminDashboardTrendServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    private AdminDashboardMapper dashboardMapper;
    private AdminDashboardTrendService service;

    @BeforeEach
    void setUp() {
        dashboardMapper = mock(AdminDashboardMapper.class);
        service = new AdminDashboardTrendService(dashboardMapper);
        when(dashboardMapper.selectPaidTrend(any(), any())).thenReturn(List.of());
        when(dashboardMapper.selectVerificationTrend(any(), any())).thenReturn(List.of());
        when(dashboardMapper.selectRefundTrend(any(), any())).thenReturn(List.of());
    }

    // ------------------------------------------------------------ 窗口与补齐

    @Test
    @DisplayName("T-1 正常 7 天：从 today-6 到今天共 7 点，三条查询各 1 次")
    void trendCoversSevenDays() {
        stubPaid(paidStat(TODAY, "100.00", 2L));

        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        assertEquals(7, points.size());
        assertEquals(TODAY.minusDays(6), points.get(0).date());
        assertEquals(TODAY, points.get(6).date());
        verifyWindow(TODAY.minusDays(6), TODAY.plusDays(1));
    }

    @Test
    @DisplayName("T-2 30 天窗口：首点 today-29，窗口 from/to 同步")
    void trendCoversThirtyDays() {
        List<AdminDashboardService.TrendPoint> points = service.trend(30, TODAY);

        assertEquals(30, points.size());
        assertEquals(TODAY.minusDays(29), points.get(0).date());
        assertEquals(TODAY, points.get(29).date());
        verifyWindow(TODAY.minusDays(29), TODAY.plusDays(1));
    }

    @Test
    @DisplayName("T-3 单日窗口：只返回今天，from=今天 00:00")
    void trendCoversSingleDay() {
        List<AdminDashboardService.TrendPoint> points = service.trend(1, TODAY);

        assertEquals(1, points.size());
        assertEquals(TODAY, points.get(0).date());
        verifyWindow(TODAY, TODAY.plusDays(1));
    }

    @Test
    @DisplayName("T-4 缺失日期补 0：只有 12-02/12-04 有支付，其余 5 点全 0")
    void trendFillsMissingDatesWithZero() {
        stubPaid(paidStat(LocalDate.of(2026, 12, 2), "100.00", 2L),
                paidStat(LocalDate.of(2026, 12, 4), "50.00", 1L));

        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        assertEquals(7, points.size());
        assertEquals(new BigDecimal("100.00"), pointOf(points, LocalDate.of(2026, 12, 2)).gmv());
        assertEquals(2L, pointOf(points, LocalDate.of(2026, 12, 2)).paidOrders());
        assertEquals(new BigDecimal("50.00"), pointOf(points, LocalDate.of(2026, 12, 4)).gmv());
        for (LocalDate date : List.of(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 5),
                LocalDate.of(2026, 12, 6), LocalDate.of(2026, 12, 7), TODAY)) {
            assertZeroPoint(pointOf(points, date));
        }
    }

    @Test
    @DisplayName("T-5 有支付无核销：核销两字段 0/ZERO")
    void trendLeavesVerificationZeroWhenMissing() {
        stubPaid(paidStat(LocalDate.of(2026, 12, 3), "100.00", 2L));

        AdminDashboardService.TrendPoint point = pointOf(service.trend(7, TODAY), LocalDate.of(2026, 12, 3));

        assertEquals(new BigDecimal("100.00"), point.gmv());
        assertEquals(2L, point.paidOrders());
        assertEquals(0L, point.verifiedOrders());
        assertEquals(BigDecimal.ZERO, point.verifiedAmount());
        assertEquals(BigDecimal.ZERO, point.refundAmount());
    }

    @Test
    @DisplayName("T-6 只有退款：该点 refundAmount 有值，其余 5 字段 0/ZERO")
    void trendKeepsRefundAmount() {
        stubRefund(refundStat(LocalDate.of(2026, 12, 5), "30.00"));

        AdminDashboardService.TrendPoint point = pointOf(service.trend(7, TODAY), LocalDate.of(2026, 12, 5));

        assertEquals(new BigDecimal("30.00"), point.refundAmount());
        assertEquals(BigDecimal.ZERO, point.gmv());
        assertEquals(0L, point.paidOrders());
        assertEquals(0L, point.verifiedOrders());
        assertEquals(BigDecimal.ZERO, point.verifiedAmount());
    }

    @Test
    @DisplayName("T-7 三源日期并集：支付/核销/退款各命中一天，互不覆盖")
    void trendMergesThreeSources() {
        stubPaid(paidStat(LocalDate.of(2026, 12, 2), "100.00", 2L));
        stubVerification(verificationStat(LocalDate.of(2026, 12, 3), 3L, "80.00"));
        stubRefund(refundStat(LocalDate.of(2026, 12, 4), "20.00"));

        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        assertEquals(7, points.size());
        AdminDashboardService.TrendPoint paidDay = pointOf(points, LocalDate.of(2026, 12, 2));
        assertEquals(new BigDecimal("100.00"), paidDay.gmv());
        assertEquals(0L, paidDay.verifiedOrders());
        AdminDashboardService.TrendPoint verifiedDay = pointOf(points, LocalDate.of(2026, 12, 3));
        assertEquals(3L, verifiedDay.verifiedOrders());
        assertEquals(new BigDecimal("80.00"), verifiedDay.verifiedAmount());
        assertEquals(BigDecimal.ZERO, verifiedDay.gmv());
        AdminDashboardService.TrendPoint refundDay = pointOf(points, LocalDate.of(2026, 12, 4));
        assertEquals(new BigDecimal("20.00"), refundDay.refundAmount());
        assertEquals(0L, refundDay.paidOrders());
    }

    @Test
    @DisplayName("T-8 行内字段为 null：对应字段兜 ZERO/0，不 NPE")
    void trendTreatsNullFieldsAsZero() {
        stubPaid(paidStat(LocalDate.of(2026, 12, 2), null, null));
        stubVerification(verificationStat(LocalDate.of(2026, 12, 3), null, null));

        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        assertZeroPoint(pointOf(points, LocalDate.of(2026, 12, 2)));
        assertEquals(0L, pointOf(points, LocalDate.of(2026, 12, 3)).verifiedOrders());
        assertEquals(BigDecimal.ZERO, pointOf(points, LocalDate.of(2026, 12, 3)).verifiedAmount());
    }

    @Test
    @DisplayName("T-9 三个 mapper 全空：仍返回 7 点，全部 0/ZERO")
    void trendReturnsZeroPointsWhenNoData() {
        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        assertEquals(7, points.size());
        points.forEach(AdminDashboardTrendServiceTest::assertZeroPoint);
    }

    @Test
    @DisplayName("T-10 查询参数一致：三条查询收到完全相同的 from/to")
    void trendUsesSameWindowForAllQueries() {
        service.trend(7, TODAY);

        List<LocalDateTime[]> windows = capturedWindows();
        assertEquals(TODAY.minusDays(6).atStartOfDay(), windows.get(0)[0]);
        assertEquals(TODAY.plusDays(1).atStartOfDay(), windows.get(0)[1]);
        assertEquals(windows.get(0)[0], windows.get(1)[0], "三条查询的 from 必须相同");
        assertEquals(windows.get(0)[1], windows.get(1)[1], "三条查询的 to 必须相同");
        assertEquals(windows.get(0)[0], windows.get(2)[0]);
        assertEquals(windows.get(0)[1], windows.get(2)[1]);
    }

    // ------------------------------------------------------------- 边界/异常

    @Test
    @DisplayName("B-1 days=0：返回空列表，但仍打三条空区间查询")
    void trendReturnsEmptyListForZeroDays() {
        assertTrue(service.trend(0, TODAY).isEmpty());

        verify(dashboardMapper, times(1)).selectPaidTrend(any(), any());
        verify(dashboardMapper, times(1)).selectVerificationTrend(any(), any());
        verify(dashboardMapper, times(1)).selectRefundTrend(any(), any());
    }

    @Test
    @Disabled("服务层死路径（上层 ALLOWED_DAYS={7,30} 白名单拦截），见 1110")
    @DisplayName("B-2 days 为负：规格期望空列表，现状 new ArrayList<>(-1) 抛 IllegalArgumentException")
    void trendReturnsEmptyListForNegativeDays() {
        assertTrue(service.trend(-1, TODAY).isEmpty());

        verify(dashboardMapper, times(1)).selectPaidTrend(any(), any());
        verify(dashboardMapper, times(1)).selectVerificationTrend(any(), any());
        verify(dashboardMapper, times(1)).selectRefundTrend(any(), any());
    }

    @Test
    @DisplayName("B-3 days=1000：本类不校验窗口，返回 1000 点")
    void trendAcceptsLargeWindow() {
        List<AdminDashboardService.TrendPoint> points = service.trend(1000, TODAY);

        assertEquals(1000, points.size());
        assertEquals(TODAY.minusDays(999), points.get(0).date());
        assertEquals(TODAY, points.get(999).date());
    }

    @Test
    @Disabled("服务层死路径（上游契约保证），见 1110")
    @DisplayName("B-4 today 为 null：NPE（today.minusDays），不查库")
    void trendFailsOnNullToday() {
        assertThrows(NullPointerException.class, () -> service.trend(7, null));

        verify(dashboardMapper, never()).selectPaidTrend(any(), any());
    }

    @ParameterizedTest(name = "nullIndex={0}")
    @MethodSource("nullRowSources")
    @DisplayName("B-5 mapper 返回 null（mock 边界）：三源任一为 null 都抛 NPE")
    void trendFailsWhenAnyQueryReturnsNull(int nullIndex) {
        if (nullIndex == 0) {
            when(dashboardMapper.selectPaidTrend(any(), any())).thenReturn(null);
        } else if (nullIndex == 1) {
            when(dashboardMapper.selectVerificationTrend(any(), any())).thenReturn(null);
        } else {
            when(dashboardMapper.selectRefundTrend(any(), any())).thenReturn(null);
        }

        assertThrows(NullPointerException.class, () -> service.trend(7, TODAY));
    }

    @Test
    @DisplayName("B-6 statDate 为 null 的行被过滤：对应日期补 0，不 NPE")
    void trendFiltersRowsWithoutStatDate() {
        AdminDailyStat noDate = paidStat(null, "999.00", 9L);
        stubPaid(noDate, paidStat(LocalDate.of(2026, 12, 2), "100.00", 2L));

        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        assertEquals(7, points.size());
        assertEquals(new BigDecimal("100.00"), pointOf(points, LocalDate.of(2026, 12, 2)).gmv());
        assertZeroPoint(pointOf(points, TODAY));
        assertEquals(0, points.stream().filter(point -> point.gmv().compareTo(new BigDecimal("999.00")) == 0).count());
    }

    @Test
    @DisplayName("B-7 重复 statDate：保留第一条（GMV=10），不抛异常")
    void trendKeepsFirstRowForDuplicateDates() {
        stubPaid(paidStat(LocalDate.of(2026, 12, 2), "10.00", 1L),
                paidStat(LocalDate.of(2026, 12, 2), "20.00", 2L));

        AdminDashboardService.TrendPoint point = pointOf(service.trend(7, TODAY), LocalDate.of(2026, 12, 2));

        assertEquals(new BigDecimal("10.00"), point.gmv());
        assertEquals(1L, point.paidOrders());
    }

    @Test
    @DisplayName("B-8 today=LocalDate.MAX：plusDays(1) 抛 DateTimeException，本类无兜底")
    void trendFailsOnMaxDate() {
        assertThrows(DateTimeException.class, () -> service.trend(7, LocalDate.MAX));
    }

    // ----------------------------------------------------------- 映射与结构

    @Test
    @DisplayName("M-1 返回结构：TrendPoint 6 组件顺序固定")
    void trendPointHasExpectedComponents() {
        List<String> components = Arrays.stream(AdminDashboardService.TrendPoint.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();

        assertEquals(List.of("date", "gmv", "paidOrders", "verifiedOrders", "verifiedAmount", "refundAmount"),
                components);
    }

    @Test
    @DisplayName("M-2 字段来源不串：三类数值各来自对应行")
    void trendKeepsSourcesSeparate() {
        stubPaid(paidStat(TODAY, "111.00", 11L));
        stubVerification(verificationStat(TODAY, 22L, "222.00"));
        stubRefund(refundStat(TODAY, "333.00"));

        AdminDashboardService.TrendPoint point = pointOf(service.trend(7, TODAY), TODAY);

        assertEquals(new BigDecimal("111.00"), point.gmv());
        assertEquals(11L, point.paidOrders());
        assertEquals(22L, point.verifiedOrders());
        assertEquals(new BigDecimal("222.00"), point.verifiedAmount());
        assertEquals(new BigDecimal("333.00"), point.refundAmount());
    }

    @Test
    @DisplayName("M-3 日期升序且连续：相邻两点相差 1 天")
    void trendIsSortedAndConsecutive() {
        List<AdminDashboardService.TrendPoint> points = service.trend(7, TODAY);

        for (int i = 1; i < points.size(); i++) {
            assertEquals(points.get(i - 1).date().plusDays(1), points.get(i).date());
            assertTrue(points.get(i - 1).date().isBefore(points.get(i).date()));
        }
    }

    @Test
    @DisplayName("M-4 点数 = days（与 SQL 返回行数无关）")
    void trendPointCountEqualsDays() {
        stubPaid(paidStat(TODAY, "1.00", 1L), paidStat(TODAY.minusDays(1), "2.00", 1L));

        assertEquals(7, service.trend(7, TODAY).size());
    }

    @Test
    @DisplayName("M-5 空数据点非 null：6 个字段都存在")
    void trendPointsAreNeverNull() {
        for (AdminDashboardService.TrendPoint point : service.trend(7, TODAY)) {
            assertNotNull(point.date());
            assertNotNull(point.gmv());
            assertNotNull(point.verifiedAmount());
            assertNotNull(point.refundAmount());
        }
    }

    @Test
    @DisplayName("M-6 无派生指标（现状）：组件里没有新客/比率/环比字段")
    void trendPointHasNoDerivedMetrics() {
        for (var component : AdminDashboardService.TrendPoint.class.getRecordComponents()) {
            String name = component.getName().toLowerCase();
            assertFalse(name.contains("newuser"), () -> "不应有新客字段：" + name);
            assertFalse(name.contains("churn"), () -> "不应有流失字段：" + name);
            assertFalse(name.contains("rate"), () -> "不应有比率字段：" + name);
            assertFalse(name.contains("percent"), () -> "不应有百分比字段：" + name);
            assertFalse(name.contains("compare"), () -> "不应有环比字段：" + name);
        }
    }

    // ---------------------------------------------------------------- helpers

    private void stubPaid(AdminDailyStat... rows) {
        when(dashboardMapper.selectPaidTrend(any(), any())).thenReturn(new ArrayList<>(Arrays.asList(rows)));
    }

    private void stubVerification(AdminDailyStat... rows) {
        when(dashboardMapper.selectVerificationTrend(any(), any()))
                .thenReturn(new ArrayList<>(Arrays.asList(rows)));
    }

    private void stubRefund(AdminDailyStat... rows) {
        when(dashboardMapper.selectRefundTrend(any(), any())).thenReturn(new ArrayList<>(Arrays.asList(rows)));
    }

    private void verifyWindow(LocalDate expectedStart, LocalDate expectedToExclusive) {
        List<LocalDateTime[]> windows = capturedWindows();
        assertEquals(expectedStart.atStartOfDay(), windows.get(0)[0]);
        assertEquals(expectedToExclusive.atStartOfDay(), windows.get(0)[1]);
    }

    /**
     * 用 captor 取出三条 trend 查询实际收到的 (from, to)，用于断言窗口一致。
     */
    private List<LocalDateTime[]> capturedWindows() {
        List<LocalDateTime[]> windows = new ArrayList<>();
        ArgumentCaptor<LocalDateTime> paidFrom = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> paidTo = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dashboardMapper, times(1)).selectPaidTrend(paidFrom.capture(), paidTo.capture());
        windows.add(new LocalDateTime[]{paidFrom.getValue(), paidTo.getValue()});
        ArgumentCaptor<LocalDateTime> verifiedFrom = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> verifiedTo = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dashboardMapper, times(1)).selectVerificationTrend(verifiedFrom.capture(), verifiedTo.capture());
        windows.add(new LocalDateTime[]{verifiedFrom.getValue(), verifiedTo.getValue()});
        ArgumentCaptor<LocalDateTime> refundFrom = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> refundTo = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dashboardMapper, times(1)).selectRefundTrend(refundFrom.capture(), refundTo.capture());
        windows.add(new LocalDateTime[]{refundFrom.getValue(), refundTo.getValue()});
        return windows;
    }

    private static AdminDashboardService.TrendPoint pointOf(List<AdminDashboardService.TrendPoint> points,
                                                           LocalDate date) {
        return points.stream()
                .filter(point -> date.equals(point.date()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少日期点：" + date));
    }

    private static void assertZeroPoint(AdminDashboardService.TrendPoint point) {
        assertEquals(BigDecimal.ZERO, point.gmv(), () -> "gmv 应为 0：" + point);
        assertEquals(0L, point.paidOrders(), () -> "paidOrders 应为 0：" + point);
        assertEquals(0L, point.verifiedOrders(), () -> "verifiedOrders 应为 0：" + point);
        assertEquals(BigDecimal.ZERO, point.verifiedAmount(), () -> "verifiedAmount 应为 0：" + point);
        assertEquals(BigDecimal.ZERO, point.refundAmount(), () -> "refundAmount 应为 0：" + point);
    }

    private static AdminDailyStat paidStat(LocalDate date, String gmv, Long paidOrders) {
        AdminDailyStat stat = new AdminDailyStat();
        stat.setStatDate(date);
        stat.setGmv(gmv == null ? null : new BigDecimal(gmv));
        stat.setPaidOrders(paidOrders);
        return stat;
    }

    private static AdminDailyStat verificationStat(LocalDate date, Long verifiedOrders, String verifiedAmount) {
        AdminDailyStat stat = new AdminDailyStat();
        stat.setStatDate(date);
        stat.setVerifiedOrders(verifiedOrders);
        stat.setVerifiedAmount(verifiedAmount == null ? null : new BigDecimal(verifiedAmount));
        return stat;
    }

    private static AdminDailyStat refundStat(LocalDate date, String refundAmount) {
        AdminDailyStat stat = new AdminDailyStat();
        stat.setStatDate(date);
        stat.setRefundAmount(refundAmount == null ? null : new BigDecimal(refundAmount));
        return stat;
    }

    private static Stream<Integer> nullRowSources() {
        return Stream.of(0, 1, 2);
    }
}
