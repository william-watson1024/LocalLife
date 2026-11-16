package com.locallife.merchant.controller;

import com.locallife.common.api.R;
import com.locallife.merchant.service.MerchantAuthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 商户登录。路径在商户拦截器的排除列表里，唯一不需要 token 的商户接口。
 * <p>
 * 登录限流（第 5 步）暂未接；这里沿用 C 端同样的入参长度限制，
 * 防止超长密码撞上 BCrypt 的 72 字节硬上限变成 500。
 */
@RestController
@RequestMapping("/api/merchant/auth")
@RequiredArgsConstructor
public class MerchantAuthController {

    private final MerchantAuthService merchantAuthService;

    public record LoginReq(
            @NotBlank @Size(max = 32, message = "手机号过长") String phone,
            @NotBlank @Size(max = 32, message = "密码过长") String password) {}

    @PostMapping("/login")
    public R<MerchantAuthService.LoginResult> login(@RequestBody @Valid LoginReq req) {
        return R.ok(merchantAuthService.login(req.phone(), req.password()));
    }
}
