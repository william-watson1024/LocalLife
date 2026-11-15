package com.locallife.auth.login;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 登录与注册的限流。
 * <p>
 * 两条原则：
 * 1. 只统计失败，成功即清零 —— 不然正常用户换设备就被拦。
 * 2. 账号维度只「提高门槛」（要求滑块），不做直接锁定 —— 否则任何人知道你的手机号
 *    就能故意输错把你锁在门外。
 */
@Service
@RequiredArgsConstructor
public class AuthRateLimiter {

    private final StringRedisTemplate redis;
    private final RedisScript<Long> incrWithTtl;

    @Value("${login.ip-window-seconds:300}") private long ipWindow;
    @Value("${login.ip-limit:20}") private int ipLimit;
    @Value("${login.ip-hour-limit:60}") private int ipHourLimit;

    @Value("${login.account-captcha-threshold:5}") private int captchaThreshold;
    @Value("${login.account-lock-threshold:10}") private int lockThreshold;
    @Value("${login.account-window-seconds:900}") private long accountWindow;

    @Value("${register.ip-hour-limit:10}") private int registerIpLimit;

    /** 登录前先看 IP 是否已被拦 */
    public void assertLoginIpAllowed(String ip) {
        assertUnderLimit("login:ipfail:" + ip, ipWindow, ipLimit,
                "登录尝试过于频繁，请 %d 秒后再试");
        assertUnderLimit("login:ipfail:h:" + ip, 3600, ipHourLimit,
                "本网络登录尝试过于频繁，请 %d 秒后再试");
    }

    /** 该账号是否需要先过滑块 */
    public boolean captchaRequired(String phone) {
        String fails = redis.opsForValue().get("login:fail:" + phone);
        if (fails == null) return false;
        long n = parse(fails);
        if (n >= lockThreshold) {
            Long ttl = redis.getExpire("login:fail:" + phone, TimeUnit.SECONDS);
            throw new BizException(ResultCode.TOO_MANY_REQUESTS,
                    "该账号尝试次数过多，请 " + (ttl == null ? accountWindow : ttl) + " 秒后再试");
        }
        return n >= captchaThreshold;
    }

    public void onLoginSuccess(String phone) {
        redis.delete("login:fail:" + phone);
    }

    public void onLoginFailure(String phone, String ip) {
        redis.execute(incrWithTtl, List.of("login:fail:" + phone), String.valueOf(accountWindow));
        redis.execute(incrWithTtl, List.of("login:ipfail:" + ip), String.valueOf(ipWindow));
        redis.execute(incrWithTtl, List.of("login:ipfail:h:" + ip), "3600");
    }

    /** 注册：同一个 IP 每小时最多 10 次 */
    public void assertRegisterIpAllowed(String ip) {
        assertUnderLimit("reg:ip:" + ip, 3600, registerIpLimit,
                "注册过于频繁，请 %d 秒后再试");
    }

    private void assertUnderLimit(String key, long windowSeconds, int max, String message) {
        Long current = redis.execute(incrWithTtl, List.of(key), String.valueOf(windowSeconds));
        if (current != null && current > max) {
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            long wait = ttl == null || ttl < 0 ? windowSeconds : ttl;
            throw new BizException(ResultCode.TOO_MANY_REQUESTS, String.format(message, wait));
        }
    }

    private long parse(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}