package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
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
 * login / register / categories 都在商户拦截器的排除列表里，是不需要商户 token 的接口；
 * PUT /password 反过来必须带商户 token，刻意不加入排除列表。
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

    /**
     * 商户登录：只做 IP 维度限流，不接滑块/验证码。
     * <p>
     * 取舍：商户登录页没有滑块组件，本期不扩前端验证码链路，所以这里只用
     * {@link AuthRateLimiter} 的 IP 维度配额；账号维度（要求滑块）仍只服务 C 端登录。
     * <p>
     * IP 配额按 IP 全局共享：商户登录和 C 端登录读写的是同一组
     * {@code login:ipfail:<ip>} / {@code login:ipfail:h:<ip>} 计数，
     * 也就是同一个出口在两端的尝试合起来受同一个上限（默认 5 分钟 20 次、1 小时 60 次）约束。
     * 这是有意的：换一个入口不该让同一来源 IP 的爆破成本变低。
     * <p>
     * 检查只读、失败才计数：成功登录不占 IP 额度，一次失败也只记一次。
     */
    @PostMapping("/login")
    public R<MerchantAuthService.LoginResult> login(@RequestBody @Valid LoginReq req,
                                                    HttpServletRequest request) {
        String ip = clientIpResolver.resolve(request);
        authRateLimiter.assertLoginIpAllowed(ip);

        MerchantAuthService.LoginResult result;
        try {
            result = merchantAuthService.login(req.phone(), req.password());
        } catch (RuntimeException e) {
            // 登录失败（密码错、账号禁用、商户停用）才计数，然后把原业务异常原样抛给全局处理器
            authRateLimiter.onLoginFailure(req.phone(), ip);
            throw e;
        }
        // 成功只清账号维度的失败数；IP 窗口计数留给窗口自然过期
        authRateLimiter.onLoginSuccess(req.phone());
        return R.ok(result);
    }

    public record ChangePasswordReq(
            @NotBlank(message = "请输入原密码")
            @Size(min = 6, max = 32, message = "原密码长度为 6-32 位") String oldPassword,
            @NotBlank(message = "请输入新密码")
            @Size(min = 6, max = 32, message = "新密码长度为 6-32 位") String newPassword) {}

    /**
     * 修改密码：需要商户 token，因此不能加入拦截器的排除列表。
     * <p>
     * 只改当前 token 里 staffId 对应的那条记录，入参不带 id，杜绝越权改别人的密码。
     * <p>
     * 注意项目 JWT 是无状态的，没有 token 版本号/黑名单：改密后已签发的旧 token
     * 在过期（默认 12 小时）前仍然有效，不会把其他设备上的登录踢下线。
     * 本期不做 token 版本机制，这里只更新 password_hash，下次登录才必须用新密码。
     */
    @PutMapping("/password")
    public R<Void> changePassword(@RequestBody @Valid ChangePasswordReq req) {
        merchantAuthService.changePassword(MerchantContext.staffId(),
                req.oldPassword(), req.newPassword());
        return R.ok();
    }

    /**
     * 商家自助注册：注册后进入<b>待审核</b>，返回 {@code RegisterResult}（不含 token），
     * 审核通过后前端再走登录拿 token。
     * <p>
     * IP 配额只读检查放在最前面，成功落库后才计数；验证码错、手机号重复这些失败尝试不占额度。
     */
    @PostMapping("/register")
    public R<MerchantAuthService.RegisterResult> register(@RequestBody @Valid RegisterReq req,
                                                          HttpServletRequest request) {
        String ip = clientIpResolver.resolve(request);
        authRateLimiter.assertRegisterIpAllowed(ip);
        MerchantAuthService.RegisterResult result = merchantAuthService.register(
                new MerchantAuthService.RegisterCommand(req.phone(), req.code(), req.password(),
                        req.storeName(), req.category(), req.address()));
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
