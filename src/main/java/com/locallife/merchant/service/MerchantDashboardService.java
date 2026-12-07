package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import com.locallife.order.readmodel.MerchantVerification;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.order.readmodel.MerchantVerificationSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商家经营数据（核销口径）。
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
 */
@Service
@RequiredArgsConstructor
public class MerchantDashboardService {

    private final MerchantVerificationMapper verificationMapper;
    private final MerchantStaffMapper staffMapper;

    /** 三组统计卡的数据，金额单位元。 */
    public record Overview(
            long todayCount,
            BigDecimal todayAmount,
            long weekCount,
            BigDecimal weekAmount,
            long totalCount,
            BigDecimal totalAmount) {}

    /** 核销流水的一行；staffName 由 merchant_staff 批量映射，缺失时为 null。 */
    public record VerificationRow(
            LocalDateTime verifiedAt,
            String orderNo,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            String voucherCode,
            String staffName) {}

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

    /**
     * 核销流水分页。from/to 都是 yyyy-MM-dd 的闭区间日期，to 含当天，
     * 所以上界取 {@code to + 1 天 00:00} 的开区间。
     * <p>
     * 排序用 verified_at DESC、order_no DESC：同一秒内多笔核销时，订单号做稳定的
     * tie-breaker，翻页不会重复或漏行。
     */
    public PageResult<VerificationRow> verifications(Long merchantId, String fromRaw, String toRaw,
                                                     PageQuery query) {
        LocalDate from = parseDate(fromRaw, "开始日期");
        LocalDate to = parseDate(toRaw, "结束日期");
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }

        LambdaQueryWrapper<MerchantVerification> wrapper = new LambdaQueryWrapper<MerchantVerification>()
                .eq(MerchantVerification::getMerchantId, merchantId)
                .ge(from != null, MerchantVerification::getVerifiedAt,
                        from == null ? null : from.atStartOfDay())
                .lt(to != null, MerchantVerification::getVerifiedAt,
                        to == null ? null : to.plusDays(1).atStartOfDay())
                .orderByDesc(MerchantVerification::getVerifiedAt)
                .orderByDesc(MerchantVerification::getOrderNo);

        Page<MerchantVerification> page = query.toPage();
        IPage<MerchantVerification> result = verificationMapper.selectPage(page, wrapper);
        Map<Long, String> staffNames = staffNames(result.getRecords());

        Page<VerificationRow> out = new Page<>(
                result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(row -> new VerificationRow(
                        row.getVerifiedAt(),
                        row.getOrderNo(),
                        row.getProductTitle(),
                        row.getQuantity(),
                        row.getPayAmount(),
                        row.getVoucherCode(),
                        staffNames.get(row.getStaffId())))
                .toList());
        return PageResult.of(out);
    }

    /** 一次批量取店员名，避免每行回表；staff_id 在核销记录里非空。 */
    private Map<Long, String> staffNames(List<MerchantVerification> rows) {
        Set<Long> ids = rows.stream()
                .map(MerchantVerification::getStaffId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) return Map.of();
        return staffMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(MerchantStaff::getId, MerchantStaff::getName, (a, b) -> a));
    }

    private LocalDate parseDate(String raw, String label) {
        if (!StringUtils.hasText(raw)) return null;
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(ResultCode.PARAM_ERROR, label + "格式应为 yyyy-MM-dd");
        }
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
