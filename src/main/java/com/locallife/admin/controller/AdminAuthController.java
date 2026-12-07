package com.locallife.admin.controller;

import com.locallife.admin.service.AdminAccountService;
import com.locallife.common.security.AdminContext;
import com.locallife.auth.captcha.SliderCaptchaService;
import com.locallife.auth.login.AuthRateLimiter;
import com.locallife.common.api.R;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端独立登录入口 / 当前账号 / 改密。
 * <p>
 * 账号来自 {@code admin_user}（不再借 C 端 {@code user} + {@code is_admin}），登录成功签发
 * type=admin 的 JWT；C 端 token 进不了管理接口，admin token 也进不了 C 端。
 * <p>
 * 登录限流和 C 端一样分 IP/账号两个维度，但 key 前缀独立（{@code login:admin:*}）：
 * IP 失败计数触发限流，账号失败计数达到阈值后要求先过滑块（428），防止爆破。
 * 管理端前端可以暂不弹滑块，但接口语义与 C 端一致。
 * <p>
 * 本 controller 的 {@code /api/admin/auth/me}、{@code /password} 需要 admin token，
 * 由 {@code AdminAuthInterceptor} 校验；只有 {@code /login} 在 {@code WebConfig} 排除。
 */
@RestController
@RequestMapping("/api/admin/auth")
@RequiredArgsConstructor
public class AdminAuthController {

    private final AdminAccountService adminAccountService;
    private final SliderCaptchaService sliderCaptchaService;
    private final AuthRateLimiter authRateLimiter;
    private final ClientIpResolver clientIpResolver;

    /**
     * 登录请求：username 只卡上限 32（历史/迁移账号仍可登录），password 上限 32 与 BCrypt 口径一致；
     * passToken 是滑块通过后的一次性凭证，和 C 端登录共用同一个 SliderCaptchaService。
     */
    public record LoginReq(
            @NotBlank(message = "请输入账号")
            @Size(max = 32, message = "账号过长") String username,
            @NotBlank(message = "请输入密码")
            @Size(max = 32, message = "密码过长") String password,
            @Size(max = 64) String passToken) {}

    /**
     * 改密请求：oldPassword 只要求非空（兼容迁移来的短密码，例如 admin/admin 的 5 位），
     * newPassword 统一 6-32，和账号创建/重置密码的口径一致。
     */
    public record ChangePasswordReq(
            @NotBlank(message = "请输入原密码")
            @Size(max = 32, message = "原密码过长") String oldPassword,
            @NotBlank(message = "请输入新密码")
            @Size(min = 6, max = 32, message = "新密码长度为 6-32 位") String newPassword) {}

    @PostMapping("/login")
    public R<AdminAccountService.LoginResult> login(@RequestBody @Valid LoginReq req,
                                                    HttpServletRequest request) {
        String username = req.username().trim();
        String ip = clientIpResolver.resolve(request);
        // ① IP 维度：只读检查，不占额度；失败才在下面计数
        authRateLimiter.assertAdminLoginIpAllowed(ip);

        // ② 账号维度：失败达阈值时要求先过滑块，和 C 端登录共用同一套滑块服务
        if (authRateLimiter.adminCaptchaRequired(username)) {
            if (req.passToken() == null || req.passToken().isBlank()) {
                throw new BizException(ResultCode.CAPTCHA_REQUIRED, "该账号需要先完成安全验证");
            }
            sliderCaptchaService.consumePassToken(req.passToken(), ip);
        }

        try {
            AdminAccountService.LoginResult result =
                    adminAccountService.login(username, req.password());
            authRateLimiter.onAdminLoginSuccess(username);
            return R.ok(result);
        } catch (BizException e) {
            // 密码错误、账号禁用都计入失败次数：不签发 token，也不清空风控计数
            authRateLimiter.onAdminLoginFailure(username, ip);
            throw e;
        }
    }

    /** 当前管理员资料：{adminId, username, name, role, status, createdAt}。 */
    @GetMapping("/me")
    public R<AdminAccountService.AdminProfile> me() {
        return R.ok(adminAccountService.profile(AdminContext.adminId()));
    }

    /**
     * 修改自己的密码：旧密码错误 1000「原密码不正确」；成功后旧 token 在过期前仍可用
     * （JWT 无版本号/黑名单），下次登录必须用新密码。
     */
    @PutMapping("/password")
    public R<Void> changePassword(@RequestBody @Valid ChangePasswordReq req) {
        adminAccountService.changePassword(
                AdminContext.adminId(), req.oldPassword(), req.newPassword());
        return R.ok();
    }
}
