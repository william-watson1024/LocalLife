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
    private final RedisScript<List<Object>> smsVerify;
    private final RedisScript<Long> smsIssue;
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
     * 五道闸：冷却预检 → 滑块通行证 → 冷却占用 → 配额 → 全站预算。
     * 返回值为 null 表示不回显（生产模式）；非空时是模拟验证码，供前端展示。
     */
    public String send(String phone, String ip, String passToken) {
        String cdKey = "sms:cd:" + phone;

        // 冷却的只读预检必须排在消费通行证之前。
        // 反过来的话：用户连点两次，第二次带着刚拖出来的新 passToken 撞上冷却，
        // 凭证被烧掉、短信也没发出去，等于让人白拖一次滑块。
        assertNotCoolingDown(cdKey);

        sliderCaptchaService.consumePassToken(passToken, ip);

        // 预检到 SETNX 之间还有窗口，所以这步才是真正占用冷却位，以它的结果为准。
        Boolean acquired = redis.opsForValue().setIfAbsent(cdKey, "1", Duration.ofSeconds(cooldown));
        if (!Boolean.TRUE.equals(acquired)) {
            Long left = redis.getExpire(cdKey, TimeUnit.SECONDS);
            throw new BizException(ResultCode.TOO_MANY_REQUESTS,
                    "请求过于频繁，请 " + (left == null || left < 0 ? cooldown : left) + " 秒后再试");
        }

        limit("sms:hour:" + phone, 3600, hourLimit, "该手机号请求过于频繁");
        limit("sms:day:" + phone, 86400, dayLimit, "该手机号今日发送次数已达上限");
        limit("sms:ip:" + ip, 3600, ipHourLimit, "当前网络请求过于频繁");
        limit("sms:budget", secondsToEndOfDay(), dailyBudget, "系统短信额度已用尽，请明日再试");

        String code = String.format("%06d", RND.nextInt(1_000_000));
        // 写码与清旧失败计数必须原子：只换码不清计数的话，旧码错 4 次会让新码只剩 1 次机会。
        redis.execute(smsIssue,
                List.of("sms:code:" + phone, "sms:fail:" + phone),
                code, String.valueOf(codeTtl));
        smsSender.send(phone, code);

        return mockExpose ? code : null;
    }

    /**
     * 校验 + 消费 + 计数在一个 Lua 脚本里完成。
     * 拆成多步会出现两种竞态：
     *  1) 同一个码并发提交两次，两次都通过（先读后删的经典窗口）
     *  2) 输错的同时另一个请求用正确码进来，计数被清零但码已作废
     */
    public void verifyCode(String phone, String code) {
        requireCodeFormat(code);
        List<Object> result = executeVerifyScript(phone, code);

        long status = statusOf(result);
        if (status == 1) {
            return;
        }
        throwVerifyFailure(status, leftAttemptsOf(result));
    }

    /** 验证码只接受 6 位纯数字，先挡掉明显不合法的输入。 */
    private static void requireCodeFormat(String code) {
        if (code == null || !code.matches("\\d{6}")) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入 6 位数字验证码");
        }
    }

    /** 校验 / 消费 / 计数一并交给 Lua 脚本，避免读写之间的竞态。 */
    private List<Object> executeVerifyScript(String phone, String code) {
        return redis.execute(
                smsVerify,
                List.of("sms:code:" + phone, "sms:fail:" + phone),
                code, String.valueOf(codeTtl), String.valueOf(maxAttempts));
    }

    /** 脚本返回 [状态, 剩余次数]；结果为 null 或空表示码已不存在。 */
    private static long statusOf(List<Object> result) {
        return (result == null || result.isEmpty()) ? -1 : asLong(result.get(0));
    }

    private static long leftAttemptsOf(List<Object> result) {
        return (result == null || result.size() < 2) ? 0 : asLong(result.get(1));
    }

    /** Lua 的整型回复由 Spring Data Redis 反序列化成 Number，逐元素取值避免整表强转。 */
    private static long asLong(Object value) {
        return ((Number) value).longValue();
    }

    /** 把脚本状态码翻译成原本文案；1 已在上层直接放行。 */
    private static void throwVerifyFailure(long status, long left) {
        if (status == -1) {
            throw new BizException(ResultCode.BIZ_ERROR, "验证码已过期，请重新获取");
        }
        if (status == -2) {
            throw new BizException(ResultCode.BIZ_ERROR, "错误次数过多，验证码已失效，请重新获取");
        }
        throw new BizException(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 " + left + " 次");
    }

    /** 只读判断冷却是否还没过：不写任何东西，所以失败的请求不占额度、也不烧凭证。 */
    private void assertNotCoolingDown(String cdKey) {
        Long ttl = redis.getExpire(cdKey, TimeUnit.SECONDS);
        if (ttl == null || ttl == -2) return;                  // -2：key 根本不存在
        long wait = ttl == -1 ? cooldown : Math.max(1, ttl);   // -1：存在但没设过期，按满冷却算
        // 用 429 而不是 1000：前端据此区分「等一会儿这张凭证还能用」和「凭证本身已经失效」
        throw new BizException(ResultCode.TOO_MANY_REQUESTS, "请求过于频繁，请 " + wait + " 秒后再试");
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