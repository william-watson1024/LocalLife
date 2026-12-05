package com.locallife.auth.login;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 登录与注册的限流。
 * <p>
 * 三条原则：
 * 1. 「检查」只读、「计数」只在结果落地后写 —— 检查本身不能消耗额度，否则一次失败会被记两次，
 *    成功登录也会占额度。
 * 2. 登录失败才计数：账号维度用于触发滑块，IP 维度用于限流；成功登录只清账号维度的失败数。
 * 3. 账号维度只「提高门槛」（要求滑块），不做直接锁定 —— 否则任何人知道你的手机号
 *    就能故意输错把你锁在门外。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthRateLimiter {

    private final StringRedisTemplate redis;
    private final RedisScript<Long> incrWithTtl;

    @Value("${login.ip-window-seconds:300}") private long ipWindow;
    @Value("${login.ip-limit:20}") private int ipLimit;
    @Value("${login.ip-hour-limit:60}") private int ipHourLimit;

    @Value("${login.account-captcha-threshold:5}") private int captchaThreshold;
    @Value("${login.account-window-seconds:900}") private long accountWindow;

    @Value("${register.ip-hour-limit:10}") private int registerIpLimit;

    /**
     * 登录前检查 IP 是否已被拦。
     * <p>
     * 只读，不计数：额度由 {@link #onLoginFailure} 在失败真正发生后写入，
     * 所以成功登录不占额度、一次失败也只记一次。
     */
    public void assertLoginIpAllowed(String ip) {
        assertBelow("login:ipfail:" + ip, ipWindow, ipLimit,
                "登录尝试过于频繁，请 %d 秒后再试");
        assertBelow("login:ipfail:h:" + ip, 3600, ipHourLimit,
                "本网络登录尝试过于频繁，请 %d 秒后再试");
    }

    /**
     * 该账号是否需要先过滑块。
     * <p>
     * 只提高门槛、永不锁定：锁定会被攻击者用来把别人关在门外，
     * 而滑块在攻击者那边同样有成本，防爆破的效果并不比锁定差。
     */
    public boolean captchaRequired(String phone) {
        return parse(redis.opsForValue().get("login:fail:" + phone)) >= captchaThreshold;
    }

    /** 登录成功只清账号维度的失败数；IP 窗口计数留给窗口自然过期。 */
    public void onLoginSuccess(String phone) {
        redis.delete("login:fail:" + phone);
    }

    /** 登录失败才计数：账号维度用于触发滑块，IP 维度用于限流。 */
    public void onLoginFailure(String phone, String ip) {
        record("login:fail:" + phone, accountWindow);
        record("login:ipfail:" + ip, ipWindow);
        record("login:ipfail:h:" + ip, 3600);
    }

    // ------------------------------------------------------------------
    // 管理端登录限流：和 C 端完全独立的 key 前缀（login:admin:*），
    // 避免 C 端攻击者的失败计数把管理端账号/同一 IP 的运营登录顶掉。
    // 规则与 C 端一致：IP 只读检查、失败才计数；账号维度只提高门槛（滑块），不锁定。
    // ------------------------------------------------------------------

    public void assertAdminLoginIpAllowed(String ip) {
        assertBelow("login:admin:ipfail:" + ip, ipWindow, ipLimit,
                "登录尝试过于频繁，请 %d 秒后再试");
        assertBelow("login:admin:ipfail:h:" + ip, 3600, ipHourLimit,
                "本网络登录尝试过于频繁，请 %d 秒后再试");
    }

    public boolean adminCaptchaRequired(String username) {
        return parse(redis.opsForValue().get("login:admin:fail:" + username)) >= captchaThreshold;
    }

    public void onAdminLoginSuccess(String username) {
        redis.delete("login:admin:fail:" + username);
    }

    public void onAdminLoginFailure(String username, String ip) {
        record("login:admin:fail:" + username, accountWindow);
        record("login:admin:ipfail:" + ip, ipWindow);
        record("login:admin:ipfail:h:" + ip, 3600);
    }

    /** 注册前检查该 IP 本小时的注册数；成功注册才会增加，失败的尝试不占额度。 */
    public void assertRegisterIpAllowed(String ip) {
        assertBelow("reg:ip:" + ip, 3600, registerIpLimit,
                "注册过于频繁，请 %d 秒后再试");
    }

    /**
     * 注册成功后才计数：这是「一个出口每小时最多开几个号」的配额。
     * <p>
     * 计数失败不能把已经写库成功的注册变成 500，所以这里吞掉异常只记日志。
     */
    public void onRegisterSuccess(String ip) {
        try {
            record("reg:ip:" + ip, 3600);
        } catch (RuntimeException e) {
            log.warn("注册成功但 IP 计数写入失败: ip={}", ip, e);
        }
    }

    private void assertBelow(String key, long windowSeconds, int max, String message) {
        long current = parse(redis.opsForValue().get(key));
        if (current >= max) {
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            long wait = ttl == null || ttl < 0 ? windowSeconds : ttl;
            throw new BizException(ResultCode.TOO_MANY_REQUESTS, String.format(message, wait));
        }
    }

    private void record(String key, long windowSeconds) {
        redis.execute(incrWithTtl, List.of(key), String.valueOf(windowSeconds));
    }

    private long parse(String s) {
        if (s == null) return 0;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
