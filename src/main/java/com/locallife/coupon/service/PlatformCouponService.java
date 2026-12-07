package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
import org.springframework.util.StringUtils;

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
            LocalDateTime createdAt) {

        static PlatformCouponRow of(CouponTemplate template) {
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

    /**
     * 平台券分页：merchant_id IS NULL；status 0/1 可选，keyword 模糊匹配 title；按 id DESC。
     */
    public PageResult<PlatformCouponRow> list(Integer status, String keyword, PageQuery query) {
        requireStatus(status);
        String kw = plainKeyword(keyword);
        IPage<CouponTemplate> result = templateMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTemplate>()
                        .isNull(CouponTemplate::getMerchantId)
                        .eq(status != null, CouponTemplate::getStatus, status)
                        .like(kw != null, CouponTemplate::getTitle, kw)
                        .orderByDesc(CouponTemplate::getId));

        Page<PlatformCouponRow> out = new Page<>(result.getCurrent(), result.getSize(),
                result.getTotal());
        out.setRecords(result.getRecords().stream().map(PlatformCouponRow::of).toList());
        return PageResult.of(out);
    }

    /**
     * 新建平台券：固定 merchant_id=NULL、sale_mode=1、issued_count=0，不设置秒杀时间。
     * 校验 title 1-64、门槛 &gt;= 0、优惠 &gt; 0、发行量 1-1000000、每人限领 1-100、
     * 有效天数 1-365、状态 0/1。
     */
    public PlatformCouponRow create(CreateRequest req) {
        String title = requireTitle(req.title());
        requireThreshold(req.thresholdAmount());
        requireDiscount(req.discountAmount());
        requireTotal(req.totalCount());
        requirePerUserLimit(req.perUserLimit());
        requireValidDays(req.validDays());
        requireStatus(req.status());

        CouponTemplate template = new CouponTemplate();
        template.setMerchantId(null);
        template.setTitle(title);
        template.setThresholdAmount(req.thresholdAmount());
        template.setDiscountAmount(req.discountAmount());
        template.setTotalCount(req.totalCount());
        template.setIssuedCount(0);
        template.setPerUserLimit(req.perUserLimit());
        template.setValidDays(req.validDays());
        template.setStatus(req.status());
        template.setSaleMode(1);
        template.setStartAt(null);
        template.setEndAt(null);
        templateMapper.insert(template);
        return PlatformCouponRow.of(requirePlatform(template.getId()));
    }

    /**
     * 编辑平台券（部分更新）。totalCount 不得小于当前 issuedCount；并发领取时
     * 用条件 UPDATE 的 {@code issued_count <= newTotal} 再挡一次，避免检查后被领超。
     */
    public PlatformCouponRow update(Long id, UpdateRequest req) {
        CouponTemplate current = requirePlatform(id);
        LambdaUpdateWrapper<CouponTemplate> wrapper = new LambdaUpdateWrapper<CouponTemplate>()
                .eq(CouponTemplate::getId, id)
                .isNull(CouponTemplate::getMerchantId);
        boolean changed = applyAmountChanges(wrapper, req);
        changed |= applyRuleChanges(wrapper, current, req);
        changed |= applyStatusChange(wrapper, req);
        if (!changed) {
            throw new BizException(ResultCode.PARAM_ERROR, "没有需要修改的内容");
        }
        if (templateMapper.update(null, wrapper) == 0) {
            return resolveStaleUpdate(id, req);
        }
        return PlatformCouponRow.of(requirePlatform(id));
    }

    /** 券面内容：名称、门槛金额、优惠金额；返回本次是否提交了这些字段。 */
    private static boolean applyAmountChanges(LambdaUpdateWrapper<CouponTemplate> wrapper,
                                              UpdateRequest req) {
        boolean changed = false;
        if (req.title() != null) {
            wrapper.set(CouponTemplate::getTitle, requireTitle(req.title()));
            changed = true;
        }
        if (req.thresholdAmount() != null) {
            requireThreshold(req.thresholdAmount());
            wrapper.set(CouponTemplate::getThresholdAmount, req.thresholdAmount());
            changed = true;
        }
        if (req.discountAmount() != null) {
            requireDiscount(req.discountAmount());
            wrapper.set(CouponTemplate::getDiscountAmount, req.discountAmount());
            changed = true;
        }
        return changed;
    }

    /** 发行与领取规则：发行量（带并发安全条件）、每人限领、有效天数。 */
    private static boolean applyRuleChanges(LambdaUpdateWrapper<CouponTemplate> wrapper,
                                            CouponTemplate current, UpdateRequest req) {
        boolean changed = false;
        if (req.totalCount() != null) {
            requireTotal(req.totalCount());
            requireTotalNotBelowIssued(current.getIssuedCount(), req.totalCount());
            // 条件写进 WHERE：并发领取把 issued_count 推高时，这一条会更新 0 行
            wrapper.le(CouponTemplate::getIssuedCount, req.totalCount());
            wrapper.set(CouponTemplate::getTotalCount, req.totalCount());
            changed = true;
        }
        if (req.perUserLimit() != null) {
            requirePerUserLimit(req.perUserLimit());
            wrapper.set(CouponTemplate::getPerUserLimit, req.perUserLimit());
            changed = true;
        }
        if (req.validDays() != null) {
            requireValidDays(req.validDays());
            wrapper.set(CouponTemplate::getValidDays, req.validDays());
            changed = true;
        }
        return changed;
    }

    private static boolean applyStatusChange(LambdaUpdateWrapper<CouponTemplate> wrapper,
                                             UpdateRequest req) {
        if (req.status() == null) {
            return false;
        }
        requireStatus(req.status());
        wrapper.set(CouponTemplate::getStatus, req.status());
        return true;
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
        }
        return PlatformCouponRow.of(fresh);
    }

    /** 平台券启停：0 停用 / 1 启用；目标必须是 merchant_id IS NULL 的平台券。 */
    public PlatformCouponRow updateStatus(Long id, int status) {
        requireStatus(status);
        requirePlatform(id);
        templateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                .eq(CouponTemplate::getId, id)
                .isNull(CouponTemplate::getMerchantId)
                .set(CouponTemplate::getStatus, status));
        return PlatformCouponRow.of(requirePlatform(id));
    }

    /** 只认 merchant_id IS NULL；商家券按不存在处理，避免用 id 探测。 */
    private CouponTemplate requirePlatform(Long id) {
        CouponTemplate template = id == null ? null : templateMapper.selectById(id);
        if (template == null || template.getMerchantId() != null) {
            throw new BizException(ResultCode.NOT_FOUND, "平台券不存在");
        }
        return template;
    }

    private static String requireTitle(String title) {
        String value = title == null ? "" : title.trim();
        if (value.isEmpty() || value.length() > TITLE_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "券名称长度为 1-64 个字符");
        }
        return value;
    }

    private static void requireThreshold(BigDecimal thresholdAmount) {
        if (thresholdAmount == null || thresholdAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "门槛金额不能小于 0");
        }
    }

    private static void requireDiscount(BigDecimal discountAmount) {
        if (discountAmount == null || discountAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "优惠金额必须大于 0");
        }
    }

    private static void requireTotal(Integer totalCount) {
        if (totalCount == null || totalCount < 1 || totalCount > TOTAL_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "发行量必须在 1-1000000 之间");
        }
    }

    private static void requirePerUserLimit(Integer perUserLimit) {
        if (perUserLimit == null || perUserLimit < 1 || perUserLimit > PER_USER_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "每人限领必须在 1-100 之间");
        }
    }

    private static void requireValidDays(Integer validDays) {
        if (validDays == null || validDays < 1 || validDays > VALID_DAYS_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "有效天数必须在 1-365 之间");
        }
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != 0 && status != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "券状态不正确");
        }
    }

    private static String plainKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
