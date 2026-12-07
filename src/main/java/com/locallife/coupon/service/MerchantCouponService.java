package com.locallife.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.seckill.CouponSeckillService;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家侧券管理：只能看/改自己店的券。
 * <p>
 * 本版不做编辑和删除：券一旦发出去，模板就是快照，改模板会让已发券和活动对不上。
 * 停用走 {@code status=0}，重新上架会按 DB 里已发出的数量重建 Redis 库存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MerchantCouponService {

    private final CouponTemplateMapper templateMapper;
    private final CouponSeckillService seckillService;
    private final CouponDetailService detailService;
    private final CouponDetailIndex detailIndex;

    public record CreateCouponRequest(
            @NotBlank(message = "请输入券名称") @Size(max = 64, message = "券名称过长") String title,
            @NotNull(message = "请输入门槛金额")
            @DecimalMin(value = "0.01", message = "门槛金额必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "门槛金额最多两位小数") BigDecimal thresholdAmount,
            @NotNull(message = "请输入优惠金额")
            @DecimalMin(value = "0.01", message = "优惠金额必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "优惠金额最多两位小数") BigDecimal discountAmount,
            @NotNull(message = "请输入发行量") @Min(1) @Max(100000) Integer totalCount,
            @NotNull(message = "请输入每人限领") @Min(1) @Max(10) Integer perUserLimit,
            @NotNull(message = "请输入有效天数") @Min(1) @Max(365) Integer validDays,
            @NotNull(message = "请选择券类型") @Min(1) @Max(3) Integer saleMode,
            LocalDateTime startAt,
            LocalDateTime endAt) {}

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态") @Min(0) @Max(1) Integer status) {}

    public CouponTemplate create(Long merchantId, CreateCouponRequest req) {
        validate(req);

        CouponTemplate tpl = new CouponTemplate();
        tpl.setMerchantId(merchantId);
        tpl.setTitle(req.title().trim());
        tpl.setThresholdAmount(req.thresholdAmount());
        tpl.setDiscountAmount(req.discountAmount());
        tpl.setTotalCount(req.totalCount());
        tpl.setIssuedCount(0);
        tpl.setPerUserLimit(req.perUserLimit());
        tpl.setValidDays(req.validDays());
        tpl.setSaleMode(req.saleMode());
        tpl.setStatus(1);
        if (Integer.valueOf(2).equals(req.saleMode())) {
            tpl.setStartAt(req.startAt());
            tpl.setEndAt(req.endAt());
        }
        if (Integer.valueOf(2).equals(tpl.getSaleMode())) {
            detailIndex.insertFlash(tpl);
            detailService.afterCreate(tpl.getId());
            try {
                seckillService.prepare(tpl, false);
            } catch (RuntimeException e) {
                // 建券不能因为 Redis 挂了失败：首次抢券会按 DB 懒加载
                log.warn("[商家券] 秒杀缓存预热失败 templateId={}", tpl.getId(), e);
            }
        } else {
            templateMapper.insert(tpl);
        }
        return tpl;
    }

    public PageResult<CouponTemplate> list(Long merchantId, Integer status, Integer saleMode,
                                           PageQuery query) {
        if (status != null && (status < 0 || status > 1)) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
        if (saleMode != null && (saleMode < 1 || saleMode > 3)) {
            throw new BizException(ResultCode.PARAM_ERROR, "券类型不正确");
        }
        return PageResult.of(templateMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getMerchantId, merchantId)
                        .eq(status != null, CouponTemplate::getStatus, status)
                        .eq(saleMode != null, CouponTemplate::getSaleMode, saleMode)
                        .orderByDesc(CouponTemplate::getId)));
    }

    public CouponTemplate updateStatus(Long merchantId, Long id, int status) {
        CouponTemplate tpl = templateMapper.selectById(id);
        if (tpl == null || !merchantId.equals(tpl.getMerchantId())) {
            // 不区分不存在和不是本店，避免用 id 探测别家券
            throw new BizException(ResultCode.NOT_FOUND, "优惠券不存在");
        }
        if (status == 1 && Integer.valueOf(2).equals(tpl.getSaleMode())
                && tpl.getEndAt() != null && !tpl.getEndAt().isAfter(LocalDateTime.now())) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动已结束，不能重新上架");
        }

        if (Integer.valueOf(2).equals(tpl.getSaleMode())) {
            return detailService.updateAvailability(id, () -> persistStatus(tpl, status));
        }
        return persistStatus(tpl, status);
    }

    private CouponTemplate persistStatus(CouponTemplate tpl, int status) {
        Long id = tpl.getId();
        int affected = templateMapper.update(null, new LambdaUpdateWrapper<CouponTemplate>()
                .eq(CouponTemplate::getId, id)
                .eq(CouponTemplate::getMerchantId, tpl.getMerchantId())
                .set(CouponTemplate::getStatus, status));
        if (affected == 0) {
            throw new BizException(ResultCode.NOT_FOUND, "优惠券不存在");
        }
        tpl.setStatus(status);

        if (Integer.valueOf(2).equals(tpl.getSaleMode())) {
            try {
                if (status == 1) {
                    seckillService.prepare(tpl, true);
                } else {
                    seckillService.evict(id);
                }
            } catch (RuntimeException e) {
                log.warn("[商家券] 更新秒杀缓存失败 templateId={} status={}", id, status, e);
            }
        }
        return tpl;
    }

    private void validate(CreateCouponRequest req) {
        requireTitle(req.title());
        requireDiscountWithinThreshold(req.thresholdAmount(), req.discountAmount());
        if (!Integer.valueOf(2).equals(req.saleMode())) {
            requireNoSchedule(req.startAt(), req.endAt());
            return;
        }
        requireFlashSchedule(req.startAt(), req.endAt());
    }

    private static void requireTitle(String title) {
        if (!StringUtils.hasText(title)) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入券名称");
        }
    }

    private static void requireDiscountWithinThreshold(BigDecimal thresholdAmount,
                                                       BigDecimal discountAmount) {
        if (discountAmount.compareTo(thresholdAmount) > 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "优惠金额不能大于门槛金额");
        }
    }

    /** 普通券不允许携带活动时间。 */
    private static void requireNoSchedule(LocalDateTime startAt, LocalDateTime endAt) {
        if (startAt != null || endAt != null) {
            throw new BizException(ResultCode.PARAM_ERROR, "普通券不需要活动时间");
        }
    }

    /** 秒杀券必须有完整且位于将来的活动时间窗。 */
    private static void requireFlashSchedule(LocalDateTime startAt, LocalDateTime endAt) {
        if (startAt == null || endAt == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "秒杀券必须设置开始和结束时间");
        }
        if (!startAt.isBefore(endAt)) {
            throw new BizException(ResultCode.PARAM_ERROR, "开始时间必须早于结束时间");
        }
        if (!endAt.isAfter(LocalDateTime.now())) {
            throw new BizException(ResultCode.PARAM_ERROR, "结束时间必须晚于当前时间");
        }
    }
}
