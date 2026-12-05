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
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端独立登录入口。
 * <p>
 * 账号体系仍然只有 {@code user} 表（{@code is_admin} 位），但入口和 C 端分开：
 * 管理端只能从这里登录，C 端 {@code /api/auth/login} 不再给管理员签发 token。
 * 这样前端不需要拿着一个「能登录但页面拒绝」的 token 再做二次判断。
 * <p>
 * 复用 {@link UserService#login} 的账号密码校验，认证失败/禁用/密码错误的提示
 * 与 C 端完全一致；只有校验通过后仍不是管理员，才返回「非管理员账号」。
 * 登录限流也与 {@link AuthController} 保持同一套：IP 失败计数 → 拒绝，
 * 账号失败计数 → 达到阈值先过滑块，成功登录只清账号维度的计数。
 * <p>
 * 这个接口在 {@code WebConfig} 里从 C 端 {@code AuthInterceptor} 排除：
 * 登录本身没有 token，不能要求 Authorization。管理接口的 {@code AdminGuard} 校验不在这里，
 * 由拿到 token 后的 {@code /api/admin/**} 业务接口各自负责。
 */
@RestController
@RequestMapping("/api/admin/auth")
@RequiredArgsConstructor
public class AdminAuthController {

    private final UserService userService;
    private final SliderCaptchaService sliderCaptchaService;
    private final AuthRateLimiter authRateLimiter;
    private final ClientIpResolver clientIpResolver;

    /**
     * 请求体直接复用 {@link AuthController.LoginReq}：phone/password/passToken
     * 的长度与校验规则只有一份，避免两条登录入口的口径漂移。
     */
    @PostMapping("/login")
    public R<UserService.LoginResult> login(@RequestBody @Valid AuthController.LoginReq req,
                                            HttpServletRequest request) {
        String ip = clientIpResolver.resolve(request);
        // ① IP 维度：只读检查，不占额度；失败才在下面计数
        authRateLimiter.assertLoginIpAllowed(ip);

        // ② 账号维度：失败达阈值时要求先过滑块，和 C 端登录共用同一份计数
        if (authRateLimiter.captchaRequired(req.phone())) {
            if (req.passToken() == null || req.passToken().isBlank()) {
                throw new BizException(ResultCode.CAPTCHA_REQUIRED, "该账号需要先完成安全验证");
            }
            sliderCaptchaService.consumePassToken(req.passToken(), ip);
        }

        try {
            UserService.LoginResult result = userService.login(req.phone(), req.password());
            if (!result.isAdmin()) {
                // 只有凭据正确才会走到这里：明确告知走用户端，不泄露密码是否正确以外的信息
                throw new BizException(ResultCode.BIZ_ERROR, "非管理员账号，请使用用户端登录");
            }
            authRateLimiter.onLoginSuccess(req.phone());
            return R.ok(result);
        } catch (BizException e) {
            // 密码错误、账号禁用、非管理员都计入失败次数：不签发 token，也不清空风控计数
            authRateLimiter.onLoginFailure(req.phone(), ip);
            throw e;
        }
    }
}
