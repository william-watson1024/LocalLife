package com.locallife.auth.sms;

import com.locallife.auth.captcha.SliderCaptchaService;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class SmsService {

    private static final SecureRandom RND = new SecureRandom();

    private final StringRedisTemplate redis;
    private final RedisScript<Long> incrWithTtl;
    private final SmsSender smsSender;
    private final SliderCaptchaService sliderCaptchaService;

    @Value("${sms.code-ttl-seconds:300}") private long codeTtl;
    @Value("${sms.cooldown-seconds:60}") private long cooldown;
    @Value("${sms.hour-limit:5}") private int hourLimit;
    @Value("${sms.day-limit:10}") private int dayLimit;
    @Value("${sms.ip-hour-limit:20}") private int ipHourLimit;
    @Value("${sms.daily-budget:5000}") private int dailyBudget;
    @Value("${sms.max-attempts:5}") private int maxAttempts;
    @Value("${sms.mock-expose:false}") private boolean mockExpose;

    /**
     * 四道闸：滑块通行证 → 冷却 → 配额 → 全站预算。
     * 返回值为 null 表示不回显（生产模式）；非空时是模拟验证码，供前端展示。
     */
    public String send(String phone, String ip, String passToken) {
        sliderCaptchaService.consumePassToken(passToken, ip);

        String cdKey = "sms:cd:" + phone;
        Boolean acquired = redis.opsForValue().setIfAbsent(cdKey, "1", Duration.ofSeconds(cooldown));
        if (!Boolean.TRUE.equals(acquired)) {
            Long left = redis.getExpire(cdKey, TimeUnit.SECONDS);
            throw new BizException(ResultCode.BIZ_ERROR,
                    "请求过于频繁，请 " + (left == null ? cooldown : left) + " 秒后再试");
        }

        limit("sms:hour:" + phone, 3600, hourLimit, "该手机号请求过于频繁");
        limit("sms:day:" + phone, 86400, dayLimit, "该手机号今日发送次数已达上限");
        limit("sms:ip:" + ip, 3600, ipHourLimit, "当前网络请求过于频繁");
        limit("sms:budget", secondsToEndOfDay(), dailyBudget, "系统短信额度已用尽，请明日再试");

        String code = String.format("%06d", RND.nextInt(1_000_000));
        redis.opsForValue().set("sms:code:" + phone, code, Duration.ofSeconds(codeTtl));
        smsSender.send(phone, code);

        return mockExpose ? code : null;
    }

    public void verifyCode(String phone, String code) {
        if (code == null || !code.matches("\\d{6}")) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入 6 位数字验证码");
        }
        String key = "sms:code:" + phone;
        String expected = redis.opsForValue().get(key);
        if (expected == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "验证码已过期，请重新获取");
        }
        if (expected.equals(code)) {
            redis.delete(key);
            redis.delete("sms:fail:" + phone);
            return;
        }

        Long fails = redis.execute(incrWithTtl, List.of("sms:fail:" + phone), String.valueOf(codeTtl));
        long used = fails == null ? 1 : fails;
        if (used >= maxAttempts) {
            redis.delete(key);
            redis.delete("sms:fail:" + phone);
            throw new BizException(ResultCode.BIZ_ERROR, "错误次数过多，验证码已失效，请重新获取");
        }
        throw new BizException(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 " + (maxAttempts - used) + " 次");
    }

    private void limit(String key, long ttlSeconds, int max, String message) {
        Long current = redis.execute(incrWithTtl, List.of(key), String.valueOf(ttlSeconds));
        if (current != null && current > max) {
            throw new BizException(ResultCode.BIZ_ERROR, message);
        }
    }

    private long secondsToEndOfDay() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime end = now.toLocalDate().plusDays(1).atStartOfDay();
        return Math.max(1, Duration.between(now, end).getSeconds());
    }
}