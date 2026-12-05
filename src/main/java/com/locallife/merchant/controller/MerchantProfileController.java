package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.R;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.service.MerchantProfileService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户门店资料与开业状态。身份由 {@code MerchantAuthInterceptor} 注入；
 * merchantId 永远从 token 取，不接受请求参数或请求体传入，避免改到别家的店。
 * <p>
 * 平台账号状态（merchant.status）不在这里维护：它归管理端停用/启用，商户只能改资料和开业状态。
 */
@RestController
@RequestMapping("/api/merchant/profile")
@RequiredArgsConstructor
public class MerchantProfileController {

    private final MerchantProfileService profileService;

    @GetMapping
    public R<Merchant> get() {
        return R.ok(profileService.get(MerchantContext.merchantId()));
    }

    @PutMapping
    public R<Merchant> update(
            @RequestBody @Valid MerchantProfileService.UpdateProfileRequest req) {
        return R.ok(profileService.update(MerchantContext.merchantId(), req));
    }

    @PatchMapping("/open-status")
    public R<Merchant> updateOpenStatus(
            @RequestBody @Valid MerchantProfileService.UpdateOpenStatusRequest req) {
        return R.ok(profileService.updateOpenStatus(
                MerchantContext.merchantId(), req.openStatus()));
    }
}
