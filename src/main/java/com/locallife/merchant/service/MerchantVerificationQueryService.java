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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 商家核销流水分页（核销口径）。
 * <p>
 * 与 {@link MerchantDashboardService} 的聚合统计分开：这里负责日期过滤、分页与店员名回填，
 * 统计卡只做聚合。数据同样只来自 {@code merchant_verification} 读模型，
 * 原因见 {@link MerchantDashboardService} 的类注释（orders 按 user_id 分片）。
 */
@Service
@RequiredArgsConstructor
public class MerchantVerificationQueryService {

    private final MerchantVerificationMapper verificationMapper;
    private final MerchantStaffMapper staffMapper;

    /** 核销流水的一行；staffName 由 merchant_staff 批量映射，缺失时为 null。 */
    public record VerificationRow(
            LocalDateTime verifiedAt,
            String orderNo,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            String voucherCode,
            String staffName) {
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
        Set<Long> ids = new HashSet<>();
        for (MerchantVerification row : rows) {
            if (row.getStaffId() != null) {
                ids.add(row.getStaffId());
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>();
        for (MerchantStaff staff : staffMapper.selectByIds(ids)) {
            names.putIfAbsent(staff.getId(), staff.getName());
        }
        return names;
    }

    private LocalDate parseDate(String raw, String label) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(ResultCode.PARAM_ERROR, label + "格式应为 yyyy-MM-dd");
        }
    }
}
