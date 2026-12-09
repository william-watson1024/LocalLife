package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.admin.mapper.AdminMerchantMapper;
import com.locallife.admin.model.AdminMerchantStats;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * 管理端商家详情与单店佣金率。
 * <p>
 * 之前挂在 merchant 的 {@code MerchantService} 上，导致 merchant 反向依赖 admin 的
 * {@code AdminMerchantMapper}。管理端聚合查询归 admin：admin 本来就单向依赖 merchant。
 */
@Service
@RequiredArgsConstructor
public class AdminMerchantService {

    /** 佣金率落库/展示的小数位：和 merchant_settlement.commission_rate 的 DECIMAL(5,4) 一致。 */
    private static final int RATE_SCALE = 4;

    /** 审核备注上限：和 merchant.audit_remark 的 VARCHAR(200) 一致，超长在服务层就拦掉。 */
    private static final int AUDIT_REMARK_MAX = 200;

    private final MerchantMapper merchantMapper;
    private final AdminMerchantMapper adminMerchantMapper;

    /**
     * 全局佣金率：单店没有覆盖时用它。与 {@code MerchantSettlementService} 读同一个配置项，
     * 保证「详情页看到的费率」和「结算实际使用的费率」是同一个数。
     */
    @Value("${settlement.commission-rate:0.10}")
    private BigDecimal commissionRate;

    /**
     * 平台后台商家详情：基础信息 + 单店佣金率/生效佣金率 + 店内资源与经营统计。
     * <p>
     * 与 C 端商家详情不同：这里不按 {@code status/openStatus} 过滤，停用/待开业/停业的商家
     * 也要能看，只有 id 不存在才 404「商家不存在」。统计全部来自默认库单表（商品、员工、
     * 券模板、订单读模型、核销读模型、结算账单），不扫 {@code orders} 分片。
     */
    public AdminMerchantDetail detail(Long id) {
        Merchant merchant = id == null ? null : merchantMapper.selectById(id);
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        AdminMerchantStats product = orEmpty(adminMerchantMapper.selectProductStats(id));
        AdminMerchantStats staff = orEmpty(adminMerchantMapper.countStaff(id));
        AdminMerchantStats coupon = orEmpty(adminMerchantMapper.countCouponTemplates(id));
        AdminMerchantStats order = orEmpty(adminMerchantMapper.selectOrderStats(id));
        AdminMerchantStats verification = orEmpty(adminMerchantMapper.countVerifications(id));
        AdminMerchantStats settlement = orEmpty(adminMerchantMapper.selectPendingSettlement(id));

        return new AdminMerchantDetail(
                merchant.getId(),
                merchant.getName(),
                merchant.getCategory(),
                merchant.getAddress(),
                merchant.getPhone(),
                merchant.getBusinessHours(),
                merchant.getStatus(),
                merchant.getOpenStatus(),
                merchant.getRating(),
                merchant.getCreatedAt(),
                // 覆盖值是「单店设置」的原样快照，null 表示沿用全局；生效值才是结算实际使用的费率
                merchant.getCommissionRate(),
                effectiveCommissionRate(merchant),
                nvl(product.getProductCount()),
                nvl(product.getOnShelfCount()),
                nvl(staff.getStaffCount()),
                nvl(coupon.getCouponTemplateCount()),
                nvl(order.getPaidOrderCount()),
                nvl(verification.getVerifiedOrderCount()),
                nvl(order.getGmv()),
                nvl(settlement.getPendingSettlementAmount()),
                nvl(settlement.getPendingSettlementCount()));
    }

    /**
     * 设置/清除单店佣金率：{@code null} 表示恢复全局配置，返回更新后的详情。
     * <p>
     * 只允许 0-1 且最多 4 位小数（与 {@code merchant_settlement.commission_rate} 的
     * DECIMAL(5,4) 一致），非法值一律 PARAM_ERROR。费率只影响之后生成的账单：
     * 历史账单保存的是生成时实际使用的值，不会被改写。
     */
    public AdminMerchantDetail updateCommission(Long id, BigDecimal rate) {
        // 先确认商家存在：UPDATE 受影响行数为 0 也可能是「新值与原值相同」，不能据此判 404
        if (id == null || merchantMapper.selectById(id) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        BigDecimal normalized = normalizedCommissionRate(rate);
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, id)
                .set(Merchant::getCommissionRate, normalized));
        return detail(id);
    }

    /**
     * 入驻审核：通过=1、驳回=2，同时落备注与审核时间，返回更新后的商家。
     * <p>
     * 已通过的商家不允许再审核：否则可能把正在经营的店改成驳回，让商家下次登录就被拦下。
     * 驳回之后允许再审为通过，给误判留一条恢复路径。
     * 备注超过 200 字（{@code audit_remark} 的列宽）在服务层拦掉，不让数据库静默截断。
     */
    public Merchant audit(Long id, boolean approved, String remark) {
        Merchant merchant = id == null ? null : merchantMapper.selectById(id);
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        if (merchant.getAuditStatus() != null && merchant.getAuditStatus() == Merchant.AUDIT_APPROVED) {
            throw new BizException(ResultCode.PARAM_ERROR, "该商家已通过审核");
        }
        String normalized = normalizeAuditRemark(remark);
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, id)
                .set(Merchant::getAuditStatus,
                        approved ? Merchant.AUDIT_APPROVED : Merchant.AUDIT_REJECTED)
                .set(Merchant::getAuditRemark, normalized)
                .set(Merchant::getAuditAt, LocalDateTime.now()));
        return merchantMapper.selectById(id);
    }

    /** 审核备注：null 原样（表示清空），空白归一为 null 避免存空串，超长按 200 字拦下。 */
    private static String normalizeAuditRemark(String remark) {
        if (remark == null) {
            return null;
        }
        String trimmed = remark.trim();
        if (trimmed.length() > AUDIT_REMARK_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "审核备注最多 200 字");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 生效佣金率：单店覆盖优先，否则全局配置；全局配置越界时明确报配置错误。 */
    private BigDecimal effectiveCommissionRate(Merchant merchant) {
        if (merchant.getCommissionRate() != null) {
            return merchant.getCommissionRate();
        }
        if (commissionRate == null
                || commissionRate.compareTo(BigDecimal.ZERO) < 0
                || commissionRate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "佣金率配置 settlement.commission-rate 必须在 0 到 1 之间");
        }
        return commissionRate;
    }

    /**
     * 单店佣金率校验：null 放行（恢复全局），否则必须是 0-1 且最多 4 位小数。
     * 按 4 位小数落库，避免 DECIMAL(5,4) 静默截断后「设置值」与「存储值」不一致。
     */
    private static BigDecimal normalizedCommissionRate(BigDecimal rate) {
        if (rate == null) {
            return null;
        }
        if (rate.compareTo(BigDecimal.ZERO) < 0 || rate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "佣金率必须在 0 到 1 之间");
        }
        if (rate.stripTrailingZeros().scale() > RATE_SCALE) {
            throw new BizException(ResultCode.PARAM_ERROR, "佣金率最多 4 位小数");
        }
        return rate.setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }

    private static AdminMerchantStats orEmpty(AdminMerchantStats stats) {
        return stats == null ? new AdminMerchantStats() : stats;
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * 管理端商家详情响应。
     * <p>
     * {@code commissionRate} 是单店覆盖值（可为 null，表示沿用全局）；
     * {@code effectiveCommissionRate} 是覆盖值或全局 {@code settlement.commission-rate}，
     * 也就是下一次结算真正会用的费率。统计字段都是当前快照，来自默认库读模型/单表。
     */
    public record AdminMerchantDetail(
            Long id,
            String name,
            String category,
            String address,
            String phone,
            String businessHours,
            Integer status,
            Integer openStatus,
            BigDecimal rating,
            LocalDateTime createdAt,
            BigDecimal commissionRate,
            BigDecimal effectiveCommissionRate,
            long productCount,
            long onShelfCount,
            long staffCount,
            long couponTemplateCount,
            long paidOrderCount,
            long verifiedOrderCount,
            BigDecimal gmv,
            BigDecimal pendingSettlementAmount,
            long pendingSettlementCount) {}
}
