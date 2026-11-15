package com.locallife.user.controller;

import com.locallife.auth.captcha.CaptchaService;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.R;
import com.locallife.user.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final SmsService smsService;
    private final CaptchaService captchaService;

    public record LoginReq(@NotBlank String phone, @NotBlank String password) {}

    public record RegisterReq(
            @NotBlank @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank @Pattern(regexp = "^\\d{6}$", message = "验证码为 6 位数字") String code,
            @NotBlank @Size(min = 6, max = 32) String password,
            String nickname) {}

    public record SendSmsReq(
            @NotBlank @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank String captchaId,
            @NotBlank String captchaCode) {}

    @GetMapping("/captcha")
    public R<CaptchaService.Captcha> captcha(HttpServletRequest request) {
        return R.ok(captchaService.generate(clientIp(request)));
    }

    @PostMapping("/sms/send")
    public R<Void> sendSms(@RequestBody @Valid SendSmsReq req, HttpServletRequest request) {
        smsService.send(req.phone(), clientIp(request), req.captchaId(), req.captchaCode());
        return R.ok();
    }

    @PostMapping("/register")
    public R<UserService.LoginResult> register(@RequestBody @Valid RegisterReq req) {
        return R.ok(userService.register(req.phone(), req.code(), req.password(), req.nickname()));
    }

    @PostMapping("/login")
    public R<UserService.LoginResult> login(@RequestBody @Valid LoginReq req) {
        return R.ok(userService.login(req.phone(), req.password()));
    }

    /** 反向代理下要取 X-Forwarded-For，否则所有人共用一个 IP，限流会误伤 */
    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}