package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.admin.AdminPatch;
import com.locallife.common.admin.AdminQueries;
import com.locallife.common.admin.AdminTexts;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 平台券管理：{@code coupon_template.merchant_id IS NULL} 的券即平台券，全平台通用。
 * <p>
 * 与商家券的边界：
 * <ul>
 *   <li>本服务只读/写 {@code merchant_id IS NULL} 的券；按 id 操作时若目标是商家券，
 *       统一按「平台券不存在」处理，避免用 id 探测商家券；</li>
 *   <li>平台券固定 {@code sale_mode = 1}（普通券），不参与秒杀缓存与定向发券；</li>
 *   <li>发行量只能改大或保持不变（{@code total_count >= issued_count}），
 *       防止把已经发出去的券改成负库存。</li>
 * </ul>
 * C 端展示与领券沿用现有 {@link CouponService}：列表不按商家过滤，领取
 * {@code user_coupon.merchant_id} 落 NULL，下单时 {@code OrderService} 视作任意商家可用。
 */
@Service
@RequiredArgsConstructor
public class PlatformCouponService {

    private static final int TITLE_MAX_LENGTH = 64;
    private static final int KEYWORD_MAX_LENGTH = 64;
    private static final int TOTAL_MAX = 1_000_000;
    private static final int PER_USER_MAX = 100;
    private static final int VALID_DAYS_MAX = 365;

    private final CouponTemplateMapper templateMapper;

    public record CreateRequest(
            @NotBlank(message = "请输入券名称")
            @Size(max = TITLE_MAX_LENGTH, message = "券名称长度为 1-64 个字符") String title,
            @NotNull(message = "请输入门槛金额")
            @DecimalMin(value = "0.00", message = "门槛金额不能小于 0")
            @Digits(integer = 8, fraction = 2, message = "门槛金额最多两位小数") BigDecimal thresholdAmount,
            @NotNull(message = "请输入优惠金额")
            @DecimalMin(value = "0.01", message = "优惠金额必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "优惠金额最多两位小数") BigDecimal discountAmount,
            @NotNull(message = "请输入发行量")
            @Min(value = 1, message = "发行量至少为 1")
            @Max(value = TOTAL_MAX, message = "发行量不能超过 1000000") Integer totalCount,
            @NotNull(message = "请输入每人限领")
            @Min(value = 1, message = "每人限领至少为 1")
            @Max(value = PER_USER_MAX, message = "每人限领不能超过 100") Integer perUserLimit,
            @NotNull(message = "请输入有效天数")
            @Min(value = 1, message = "有效天数至少为 1")
            @Max(value = VALID_DAYS_MAX, message = "有效天数不能超过 365") Integer validDays,
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "券状态不正确")
            @Max(value = 1, message = "券状态不正确") Integer status) {}

    /** 部分更新：null 表示不修改；状态也可在这里改。 */
    public record UpdateRequest(
            @Size(min = 1, max = TITLE_MAX_LENGTH, message = "券名称长度为 1-64 个字符") String title,
            @DecimalMin(value = "0.00", message = "门槛金额不能小于 0")
            @Digits(integer = 8, fraction = 2, message = "门槛金额最多两位小数") BigDecimal thresholdAmount,
            @DecimalMin(value = "0.01", message = "优惠金额必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "优惠金额最多两位小数") BigDecimal discountAmount,
            @Min(value = 1, message = "发行量至少为 1")
            @Max(value = TOTAL_MAX, message = "发行量不能超过 1000000") Integer totalCount,
            @Min(value = 1, message = "每人限领至少为 1")
            @Max(value = PER_USER_MAX, message = "每人限领不能超过 100") Integer perUserLimit,
            @Min(value = 1, message = "有效天数至少为 1")
            @Max(value = VALID_DAYS_MAX, message = "有效天数不能超过 365") Integer validDays,
            @Min(value = 0, message = "券状态不正确")
            @Max(value = 1, message = "券状态不正确") Integer status) {}

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "券状态不正确")
            @Max(value = 1, message = "券状态不正确") Integer status) {}

    /** 管理端列表行：只暴露平台券管理需要的字段。 */
    public record PlatformCouponRow(
            Long id,
            String title,
            BigDecimal thresholdAmount,
            BigDecimal discountAmount,
            Integer totalCount,
            Integer issuedCount,
            Integer perUserLimit,
            Integer validDays,
            Integer status,
            Integer saleMode,
            LocalDateTime startAt,
            LocalDateTime endAt,
            LocalDateTime createdAt) {}

    /**
     * 平台券分页：merchant_id IS NULL；status 0/1 可选，keyword 模糊匹配 title；按 id DESC。
     */
    public PageResult<PlatformCouponRow> list(Integer status, String keyword, PageQuery query) {
        requireStatus(status);
        String kw = AdminTexts.keyword(keyword, KEYWORD_MAX_LENGTH, "搜索关键词过长");
        return AdminQueries.page(templateMapper, query,
                new LambdaQueryWrapper<CouponTemplate>()
                        .isNull(CouponTemplate::getMerchantId)
                        .eq(CouponTemplate::getSaleMode, 1)
                        .eq(status != null, CouponTemplate::getStatus, status)
                        .like(kw != null, CouponTemplate::getTitle, kw)
                        .orderByDesc(CouponTemplate::getId),
                PlatformCouponService::toRow);
    }

    /**
     * 新建平台券：固定 merchant_id=NULL、sale_mode=1、issued_count=0，不设置秒杀时间。
     * 校验 title 1-64、门槛 &gt;= 0、优惠 &gt; 0、发行量 1-1000000、每人限领 1-100、
     * 有效天数 1-365、状态 0/1。
     */
    public PlatformCouponRow create(CreateRequest req) {
        String title = AdminTexts.required(req.title(), TITLE_MAX_LENGTH,
                "券名称长度为 1-64 个字符");
        requireThreshold(req.thresholdAmount());
        requireDiscount(req.discountAmount());
        requireTotal(req.totalCount());
        requirePerUserLimit(req.perUserLimit());
        requireValidDays(req.validDays());
        requireStatus(req.status());
        // 服务层允许不传 status：默认启用，避免 null 落进 NOT NULL 列
        int status = req.status() == null ? 0 : req.status();

        CouponTemplate template = new CouponTemplate();
        template.setMerchantId(null);
        template.setTitle(title);
        template.setThresholdAmount(req.thresholdAmount());
        template.setDiscountAmount(req.discountAmount());
        template.setTotalCount(req.totalCount());
        template.setIssuedCount(0);
        template.setPerUserLimit(req.perUserLimit());
        template.setValidDays(req.validDays());
        template.setStatus(status);
        template.setSaleMode(1);
        template.setStartAt(null);
        template.setEndAt(null);
        templateMapper.insert(template);
        return toRow(requirePlatform(template.getId()));
    }

    /**
     * 编辑平台券（部分更新）。totalCount 不得小于当前 issuedCount；并发领取时
     * 用条件 UPDATE 的 {@code issued_count <= newTotal} 再挡一次，避免检查后被领超。
     */
    public PlatformCouponRow update(Long id, UpdateRequest req) {
        CouponTemplate current = requirePlatform(id);
        AdminPatch<CouponTemplate> patch = AdminPatch.of();
        patch.where(CouponTemplate::getId, id);
        patch.whereIsNull(CouponTemplate::getMerchantId);
        patch.where(CouponTemplate::getSaleMode, 1);
        applyAmountChanges(patch, req);
        applyRuleChanges(patch, current, req);
        applyStatusChange(patch, req);
        if (!patch.changed()) {
            throw new BizException(ResultCode.PARAM_ERROR, "没有需要修改的内容");
        }
        if (templateMapper.update(null, patch.wrapper()) == 0) {
            return resolveStaleUpdate(id, req);
        }
        return toRow(requirePlatform(id));
    }

    /** 券面内容：名称、门槛金额、优惠金额；请求里没带的字段不会写。 */
    private static void applyAmountChanges(AdminPatch<CouponTemplate> patch, UpdateRequest req) {
        patch.set(CouponTemplate::getTitle, req.title(),
                v -> AdminTexts.required(v, TITLE_MAX_LENGTH, "券名称长度为 1-64 个字符"));
        patch.set(CouponTemplate::getThresholdAmount, req.thresholdAmount(),
                PlatformCouponService::requireThreshold);
        patch.set(CouponTemplate::getDiscountAmount, req.discountAmount(),
                PlatformCouponService::requireDiscount);
    }

    /** 发行与领取规则：发行量（带并发安全条件）、每人限领、有效天数。 */
    private static void applyRuleChanges(AdminPatch<CouponTemplate> patch, CouponTemplate current,
                                         UpdateRequest req) {
        if (req.totalCount() != null) {
            requireTotal(req.totalCount());
            requireTotalNotBelowIssued(current.getIssuedCount(), req.totalCount());
            // 条件写进 WHERE：并发领取把 issued_count 推高时，这一条会更新 0 行
            patch.wrapper().le(CouponTemplate::getIssuedCount, req.totalCount());
        }
        patch.set(CouponTemplate::getTotalCount, req.totalCount(),
                PlatformCouponService::requireTotal);
        patch.set(CouponTemplate::getPerUserLimit, req.perUserLimit(),
                PlatformCouponService::requirePerUserLimit);
        patch.set(CouponTemplate::getValidDays, req.validDays(),
                PlatformCouponService::requireValidDays);
    }

    private static void applyStatusChange(AdminPatch<CouponTemplate> patch, UpdateRequest req) {
        if (req.status() == null) {
            return;
        }
        requireStatus(req.status());
        patch.set(CouponTemplate::getStatus, req.status());
    }

    /** 发行量不允许改到已发出数量以下，防止出现负库存。 */
    private static void requireTotalNotBelowIssued(Integer issuedCount, int newTotal) {
        if (issuedCount != null && newTotal < issuedCount) {
            throw new BizException(ResultCode.BIZ_ERROR, "发行量不能小于已发放数量");
        }
    }

    /**
     * 条件 UPDATE 更新 0 行时判断原因：并发删除 / 已不是平台券 / 发行量条件不满足。
     * MySQL 在 useAffectedRows 模式下同值更新也会返回 0，此时按当前行返回，不误报失败。
     */
    private PlatformCouponRow resolveStaleUpdate(Long id, UpdateRequest req) {
        CouponTemplate fresh = id == null ? null : templateMapper.selectById(id);
        if (fresh == null || fresh.getMerchantId() != null) {
            throw new BizException(ResultCode.NOT_FOUND, "平台券不存在");
        }
        if (req.totalCount() != null) {
            requireTotalNotBelowIssued(fresh.getIssuedCount(), req.totalCount());
            if (!req.totalCount().equals(fresh.getTotalCount())) {
                // 0 行且值没有写成：并发回补也不能把“未执行的 UPDATE”当成功
                throw new BizException(ResultCode.BIZ_ERROR, "发行量修改未生效，请重试");
            }
        }
        return toRow(fresh);
    }

    /** 平台券启停：0 停用 / 1 启用；目标必须是 merchant_id IS NULL 的平台券。 */
    public PlatformCouponRow updateStatus(Long id, int status) {
        requireStatus(status);
        requirePlatform(id);
        templateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                .eq(CouponTemplate::getId, id)
                .isNull(CouponTemplate::getMerchantId)
                .eq(CouponTemplate::getSaleMode, 1)
                .set(CouponTemplate::getStatus, status));
        return toRow(requirePlatform(id));
    }

    /** 只认 merchant_id IS NULL；商家券按不存在处理，避免用 id 探测。 */
    private CouponTemplate requirePlatform(Long id) {
        CouponTemplate template = id == null ? null : templateMapper.selectById(id);
        if (template == null || template.getMerchantId() != null
                || !Integer.valueOf(1).equals(template.getSaleMode())) {
            throw new BizException(ResultCode.NOT_FOUND, "平台券不存在");
        }
        return template;
    }

    private static BigDecimal requireThreshold(BigDecimal thresholdAmount) {
        if (thresholdAmount == null || thresholdAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "门槛金额不能小于 0");
        }
        return thresholdAmount;
    }

    private static BigDecimal requireDiscount(BigDecimal discountAmount) {
        if (discountAmount == null || discountAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "优惠金额必须大于 0");
        }
        return discountAmount;
    }

    private static Integer requireTotal(Integer totalCount) {
        if (totalCount == null || totalCount < 1 || totalCount > TOTAL_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "发行量必须在 1-1000000 之间");
        }
        return totalCount;
    }

    private static Integer requirePerUserLimit(Integer perUserLimit) {
        if (perUserLimit == null || perUserLimit < 1 || perUserLimit > PER_USER_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "每人限领必须在 1-100 之间");
        }
        return perUserLimit;
    }

    private static Integer requireValidDays(Integer validDays) {
        if (validDays == null || validDays < 1 || validDays > VALID_DAYS_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "有效天数必须在 1-365 之间");
        }
        return validDays;
    }

    private static Integer requireStatus(Integer status) {
        if (status != null && status != 0 && status != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "券状态不正确");
        }
        return status;
    }

    /** 管理端响应行只暴露平台券管理需要的字段，不返回商户 id/审计字段。 */
    private static PlatformCouponRow toRow(CouponTemplate template) {
        return new PlatformCouponRow(
                template.getId(),
                template.getTitle(),
                template.getThresholdAmount(),
                template.getDiscountAmount(),
                template.getTotalCount(),
                template.getIssuedCount(),
                template.getPerUserLimit(),
                template.getValidDays(),
                template.getStatus(),
                template.getSaleMode(),
                template.getStartAt(),
                template.getEndAt(),
                template.getCreatedAt());
    }
}
