package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.R;
import com.locallife.order.service.VerificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 商户核销台接口。身份由 {@code MerchantAuthInterceptor} 注入，controller 只取上下文。
 */
@RestController
@RequestMapping("/api/merchant")
@RequiredArgsConstructor
public class MerchantVerifyController {

    private final VerificationService verificationService;

    public record VerifyReq(@NotBlank(message = "请输入券码") String code) {}

    /** 预览：只查不改，前端用来展示套餐和状态 */
    @GetMapping("/verify/{code}")
    public R<VerificationService.Result> preview(@PathVariable String code) {
        return R.ok(verificationService.preview(MerchantContext.merchantId(), code));
    }

    /** 执行核销：重复请求返回 alreadyVerified = true，不新增记录 */
    @PostMapping("/verify")
    public R<VerificationService.Result> verify(@RequestBody @Valid VerifyReq req) {
        return R.ok(verificationService.verify(
                MerchantContext.merchantId(), MerchantContext.staffId(), req.code()));
    }

    @GetMapping("/verifications/today")
    public R<List<VerificationService.Result>> today() {
        return R.ok(verificationService.today(MerchantContext.merchantId()));
    }
}
