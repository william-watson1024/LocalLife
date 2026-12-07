package com.locallife.user.controller;

import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.R;
import com.locallife.common.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 短信验证码发送。
 * <p>
 * 发码要带滑块 {@code passToken}：冷却、配额和验证码解析都在 {@link SmsService}，
 * 这里只把渠道返回的 mock 码（仅本地/测试）透给前端。
 * <p>
 * {@code /api/auth/**} 是公开路径，未登录也能发码。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class SmsController {

    private final SmsService smsService;
    private final ClientIpResolver clientIpResolver;

    public record SendSmsReq(
            @NotBlank @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank String passToken) {}

    @PostMapping("/sms/send")
    public R<Map<String, Object>> sendSms(@RequestBody @Valid SendSmsReq req, HttpServletRequest request) {
        String mockCode = smsService.send(req.phone(), clientIpResolver.resolve(request), req.passToken());
        Map<String, Object> data = new LinkedHashMap<>();
        if (mockCode != null) {
            data.put("mockCode", mockCode);
        }
        return R.ok(data);
    }
}
