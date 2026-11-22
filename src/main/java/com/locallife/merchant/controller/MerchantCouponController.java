package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.service.MerchantCouponService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 商户券管理。身份由 {@code MerchantAuthInterceptor} 注入；merchantId 永远从 token 取，
 * 不接受请求体传入，避免 A 店给 B 店建券。
 */
@RestController
@RequestMapping("/api/merchant/coupons")
@RequiredArgsConstructor
public class MerchantCouponController {

    private final MerchantCouponService couponService;

    @PostMapping
    public R<CouponTemplate> create(
            @RequestBody @Valid MerchantCouponService.CreateCouponRequest req) {
        return R.ok(couponService.create(MerchantContext.merchantId(), req));
    }

    @GetMapping
    public R<PageResult<CouponTemplate>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) Integer saleMode,
            PageQuery page) {
        return R.ok(couponService.list(MerchantContext.merchantId(), status, saleMode, page));
    }

    @PatchMapping("/{id}/status")
    public R<CouponTemplate> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid MerchantCouponService.UpdateStatusRequest req) {
        return R.ok(couponService.updateStatus(MerchantContext.merchantId(), id, req.status()));
    }
}
