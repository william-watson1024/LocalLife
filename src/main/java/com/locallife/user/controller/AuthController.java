package com.locallife.user.controller;

import com.locallife.auth.captcha.SliderCaptchaService;
import com.locallife.auth.login.AuthRateLimiter;
import com.locallife.common.api.R;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.web.ClientIpResolver;
import com.locallife.user.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端账号接口：注册、登录、找回密码。
 * <p>
 * 滑块验证码在 {@link CaptchaController}，短信发码在 {@link SmsController}，
 * 三个 controller 共用 {@code /api/auth} 前缀但路径互不重叠。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final SliderCaptchaService sliderCaptchaService;
    private final AuthRateLimiter authRateLimiter;
    private final ClientIpResolver clientIpResolver;

    /**
     * phone 只限长度、不限格式：调试账号 admin 需要走登录。
     * 但长度必须限死——phone 会拼进 Redis key（login:fail:{phone}），不能让调用方随便塞长串。
     * password 同样封顶：BCrypt 有 72 字节硬上限，超长输入会抛异常变成 500。
     */
    public record LoginReq(
            @NotBlank @Size(max = 32, message = "账号过长") String phone,
            @NotBlank @Size(max = 32, message = "密码过长") String password,
            @Size(max = 64) String passToken) {}

    public record RegisterReq(
            @NotBlank @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank @Pattern(regexp = "^\\d{6}$", message = "验证码为 6 位数字") String code,
            @NotBlank @Size(min = 6, max = 32) String password,
            @Size(max = 8, message = "昵称最多 8 个字符") String nickname) {}

    /**
     * 找回密码：验证码和密码长度都按注册/登录的口径卡死。
     * newPassword 统一 6-32，和 UserController 的改密请求保持一致。
     */
    public record ResetPasswordReq(
            @NotBlank @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank @Pattern(regexp = "^\\d{6}$", message = "验证码为 6 位数字") String code,
            @NotBlank @Size(min = 6, max = 32, message = "新密码长度为 6-32 位") String newPassword) {}

    @PostMapping("/register")
    public R<UserService.LoginResult> register(@RequestBody @Valid RegisterReq req,
                                               HttpServletRequest request) {
        String ip = clientIpResolver.resolve(request);
        // 只读检查：额度在注册成功后记，失败的尝试（验证码错、手机号已注册）不占额度
        authRateLimiter.assertRegisterIpAllowed(ip);
        UserService.LoginResult result = userService.register(req.phone(), req.code(), req.password(), req.nickname());
        authRateLimiter.onRegisterSuccess(ip);
        return R.ok(result);
    }

    @PostMapping("/login")
    public R<UserService.LoginResult> login(@RequestBody @Valid LoginReq req,
                                            HttpServletRequest request) {
        String ip = clientIpResolver.resolve(request);
        // ① IP 维度：只读检查，不占额度；失败才在下面计数
        authRateLimiter.assertLoginIpAllowed(ip);

        // ② 账号维度：失败达阈值时不直接锁定，而是要求过滑块
        if (authRateLimiter.captchaRequired(req.phone())) {
            if (req.passToken() == null || req.passToken().isBlank()) {
                throw new BizException(ResultCode.CAPTCHA_REQUIRED, "该账号需要先完成安全验证");
            }
            sliderCaptchaService.consumePassToken(req.passToken(), ip);
        }

        try {
            UserService.LoginResult result = userService.login(req.phone(), req.password());
            // 管理端已改为独立 admin_user 账号：带旧 is_admin 标记的 user 行不能再从 C 端进入。
            // 旧 user.is_admin 只保留给历史数据，管理端不再使用。
            if (result.isAdmin()) {
                throw new BizException(ResultCode.BIZ_ERROR, "管理员请使用管理端登录");
            }
            authRateLimiter.onLoginSuccess(req.phone());
            return R.ok(result);
        } catch (BizException e) {
            authRateLimiter.onLoginFailure(req.phone(), ip);
            throw e;
        }
    }

    /**
     * 找回密码（公开接口，AuthInterceptor 已放行 /api/auth/**）。
     * <p>
     * 只校验此前已经发出的验证码，不在这里重复发短信：发码仍走 /api/auth/sms/send，
     * 由它负责滑块 passToken、冷却和配额。验证码错误/过期/次数过多沿用 SmsService 的原有提示；
     * 验证码通过后才按手机号查用户，未注册返回「该手机号未注册」。
     * <p>
     * 和商户改密一致：项目 JWT 无版本号，重置成功后旧 token 在过期前仍然有效。
     */
    @PostMapping("/password/reset")
    public R<Void> resetPassword(@RequestBody @Valid ResetPasswordReq req) {
        userService.resetPassword(req.phone(), req.code(), req.newPassword());
        return R.ok();
    }
}
