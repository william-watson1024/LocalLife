package com.locallife.merchant.controller;

import com.locallife.auth.login.AuthRateLimiter;
import com.locallife.common.api.R;
import com.locallife.common.web.ClientIpResolver;
import com.locallife.merchant.service.MerchantAuthService;
import com.locallife.merchant.service.MerchantService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 商户登录与自助注册。
 * <p>
 * login / register / categories 都在商户拦截器的排除列表里，是不需要商户 token 的接口。
 * 入参长度沿用 C 端同样的限制，防止超长密码撞上 BCrypt 的 72 字节硬上限变成 500。
 */
@RestController
@RequestMapping("/api/merchant/auth")
@RequiredArgsConstructor
public class MerchantAuthController {

    private final MerchantAuthService merchantAuthService;
    private final MerchantService merchantService;
    private final AuthRateLimiter authRateLimiter;
    private final ClientIpResolver clientIpResolver;

    public record LoginReq(
            @NotBlank @Size(max = 32, message = "手机号过长") String phone,
            @NotBlank @Size(max = 32, message = "密码过长") String password) {}

    public record RegisterReq(
            @NotBlank(message = "请输入手机号")
            @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank(message = "请输入短信验证码")
            @Pattern(regexp = "^\\d{6}$", message = "验证码为 6 位数字") String code,
            @NotBlank(message = "请输入密码")
            @Size(min = 6, max = 32, message = "密码长度为 6-32 位") String password,
            @NotBlank(message = "请输入店铺名称")
            @Size(min = 2, max = 32, message = "店铺名称为 2-32 个字符") String storeName,
            @NotBlank(message = "请选择品类")
            @Size(max = 32, message = "品类最多 32 个字符") String category,
            @NotBlank(message = "请输入店铺地址")
            @Size(max = 255, message = "地址最多 255 个字符") String address) {}

    @PostMapping("/login")
    public R<MerchantAuthService.LoginResult> login(@RequestBody @Valid LoginReq req) {
        return R.ok(merchantAuthService.login(req.phone(), req.password()));
    }

    /**
     * 商家自助注册：注册即生效，返回和登录完全一致的 {@code LoginResult}，前端直接拿它自动登录。
     * <p>
     * IP 配额只读检查放在最前面，成功落库后才计数；验证码错、手机号重复这些失败尝试不占额度。
     */
    @PostMapping("/register")
    public R<MerchantAuthService.LoginResult> register(@RequestBody @Valid RegisterReq req,
                                                       HttpServletRequest request) {
        String ip = clientIpResolver.resolve(request);
        authRateLimiter.assertRegisterIpAllowed(ip);
        MerchantAuthService.LoginResult result = merchantAuthService.register(
                req.phone(), req.code(), req.password(),
                req.storeName(), req.category(), req.address());
        authRateLimiter.onRegisterSuccess(ip);
        return R.ok(result);
    }

    /**
     * 注册页的品类下拉。
     * <p>
     * 不能复用 C 端 {@code /api/merchants/categories}：那条路径要 C 端 token，
     * 正在注册的商家没有，所以这里单独放行一个只读接口，数据仍取自全库在营商家。
     */
    @GetMapping("/categories")
    public R<List<String>> categories() {
        return R.ok(merchantService.categories());
    }
}
