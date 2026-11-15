package com.locallife.auth;

import cloud.tianai.captcha.application.ImageCaptchaApplication;
import cloud.tianai.captcha.common.AnyMap;
import cloud.tianai.captcha.validator.common.model.dto.ImageCaptchaTrack;
import com.locallife.auth.captcha.SliderCaptchaService;
import com.locallife.auth.login.AuthRateLimiter;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 认证域的并发与限流加固验证。
 * 重点：一次性凭证在并发下只能被消费一次。
 */
@SpringBootTest
class AuthHardeningTest {

    private static final String IP = "10.9.9.9";

    @Autowired SliderCaptchaService sliderCaptchaService;
    @Autowired SmsService smsService;
    @Autowired AuthRateLimiter authRateLimiter;
    @Autowired ImageCaptchaApplication captchaApplication;
    @Autowired StringRedisTemplate redis;

    private ImageCaptchaTrack trackFor(SliderCaptchaService.Slider s, int left) {
        ImageCaptchaTrack t = new ImageCaptchaTrack();
        t.setLeft(left);
        t.setTop(0);
        t.setBgImageWidth(s.bgWidth());
        t.setBgImageHeight(s.bgHeight());
        t.setTemplateImageWidth(s.tplWidth());
        t.setTemplateImageHeight(s.tplHeight());
        t.setStartTime(new Date(System.currentTimeMillis() - 1000));
        t.setStopTime(new Date());
        List<ImageCaptchaTrack.Track> points = new ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            ImageCaptchaTrack.Track p = new ImageCaptchaTrack.Track();
            p.setX((float) left * i / 10);
            p.setY(0f);
            p.setT((float) i * 80);
            p.setType("move");
            points.add(p);
        }
        t.setTrackList(points);
        return t;
    }

    private int correctLeft(SliderCaptchaService.Slider s) {
        AnyMap cache = captchaApplication.getCacheStore().getCache("ll-captcha:" + s.captchaId());
        Float pct = (Float) cache.get("percentage");
        return Math.round(pct * s.bgWidth());
    }

    private String issuePassToken() {
        SliderCaptchaService.Slider s = sliderCaptchaService.generate(IP);
        return sliderCaptchaService.verify(IP, trackFor(s, correctLeft(s)), s.captchaId());
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("通行证：两个线程同时消费，只有一个成功")
    void passTokenConsumedOnceUnderConcurrency() throws Exception {
        String token = issuePassToken();

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                try {
                    sliderCaptchaService.consumePassToken(token, IP);
                    ok.incrementAndGet();
                } catch (BizException e) {
                    rejected.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        System.out.printf("%n[通行证] 并发=%d 成功=%d 拒绝=%d%n", threads, ok.get(), rejected.get());
        assertEquals(1, ok.get(), "一次性凭证只能被消费一次");
        assertEquals(threads - 1, rejected.get());
    }

    @Test
    @DisplayName("短信验证码：并发提交同一个码，只有一个通过")
    void smsCodeConsumedOnceUnderConcurrency() throws Exception {
        String phone = "13900" + (100000 + (int) (Math.random() * 899999));
        redis.opsForValue().set("sms:code:" + phone, "123456", Duration.ofSeconds(300));
        redis.delete("sms:fail:" + phone);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                try {
                    smsService.verifyCode(phone, "123456");
                    ok.incrementAndGet();
                } catch (BizException e) {
                    rejected.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        System.out.printf("[短信码] 并发=%d 成功=%d 拒绝=%d%n", threads, ok.get(), rejected.get());
        assertEquals(1, ok.get(), "同一个验证码只能被消费一次");
    }

    @Test
    @DisplayName("短信验证码：错误次数用尽后作废")
    void smsCodeInvalidatedAfterTooManyFailures() {
        String phone = "13901" + (100000 + (int) (Math.random() * 899999));
        redis.opsForValue().set("sms:code:" + phone, "111111", Duration.ofSeconds(300));
        redis.delete("sms:fail:" + phone);

        for (int i = 0; i < 4; i++) {
            assertThrows(BizException.class, () -> smsService.verifyCode(phone, "000000"));
        }
        assertThrows(BizException.class, () -> smsService.verifyCode(phone, "000000"));
        // 作废后，正确码也用不了
        assertThrows(BizException.class, () -> smsService.verifyCode(phone, "111111"));
        assertNull(redis.opsForValue().get("sms:code:" + phone));
    }

    @Test
    @DisplayName("短信冷却：冷却期内的请求不消耗通行证")
    void cooldownDoesNotBurnPassToken() {
        String phone = "13904" + (100000 + (int) (Math.random() * 899999));
        redis.opsForValue().set("sms:cd:" + phone, "1", Duration.ofSeconds(60));

        String token = issuePassToken();

        assertThrows(BizException.class, () -> smsService.send(phone, IP, token), "冷却命中应直接拒绝");
        // 关键断言：被冷却拒掉的那次请求不能把通行证烧掉，否则用户要重拖一次滑块
        assertDoesNotThrow(() -> sliderCaptchaService.consumePassToken(token, IP),
                "冷却拒绝不能消耗 passToken");

        redis.delete("sms:cd:" + phone);
    }

    @Test
    @DisplayName("登录限流：同 IP 失败达阈值后被拒")
    void loginIpLimited() {
        String ip = "10.1.1." + (1 + (int) (Math.random() * 200));
        String phone = "13903" + (100000 + (int) (Math.random() * 899999));
        redis.delete("login:ipfail:" + ip);
        redis.delete("login:ipfail:h:" + ip);

        // 检查是只读的：只调用检查不会累计
        for (int i = 0; i < 25; i++) {
            authRateLimiter.assertLoginIpAllowed(ip);
        }
        // 失败才计数
        for (int i = 0; i < 19; i++) {
            authRateLimiter.onLoginFailure(phone, ip);
        }
        authRateLimiter.assertLoginIpAllowed(ip);

        authRateLimiter.onLoginFailure(phone, ip);   // 第 20 次
        assertThrows(BizException.class, () -> authRateLimiter.assertLoginIpAllowed(ip));
    }

    @Test
    @DisplayName("登录限流：账号失败 5 次后要求滑块，且永不锁定")
    void accountRequiresCaptchaButNeverLocks() {
        String phone = "13902" + (100000 + (int) (Math.random() * 899999));
        String ip = "10.2.2." + (1 + (int) (Math.random() * 200));
        redis.delete("login:fail:" + phone);

        for (int i = 0; i < 4; i++) {
            authRateLimiter.onLoginFailure(phone, ip);
        }
        assertFalse(authRateLimiter.captchaRequired(phone), "4 次失败还不需要滑块");

        authRateLimiter.onLoginFailure(phone, ip);
        assertTrue(authRateLimiter.captchaRequired(phone), "5 次失败后要求滑块");

        for (int i = 0; i < 15; i++) {
            authRateLimiter.onLoginFailure(phone, ip);
        }
        assertTrue(authRateLimiter.captchaRequired(phone), "失败 20 次仍然只要求滑块，不锁定");

        authRateLimiter.onLoginSuccess(phone);
        assertFalse(authRateLimiter.captchaRequired(phone), "登录成功后清零");
    }

    @Test
    @DisplayName("注册限流：同 IP 成功注册 10 次后被拒")
    void registerIpLimited() {
        String ip = "10.3.3." + (1 + (int) (Math.random() * 200));
        redis.delete("reg:ip:" + ip);

        // 只检查不计数：失败的注册尝试不占额度
        for (int i = 0; i < 25; i++) {
            authRateLimiter.assertRegisterIpAllowed(ip);
        }

        for (int i = 0; i < 9; i++) {
            authRateLimiter.onRegisterSuccess(ip);
        }
        authRateLimiter.assertRegisterIpAllowed(ip);

        authRateLimiter.onRegisterSuccess(ip);   // 第 10 次
        assertThrows(BizException.class, () -> authRateLimiter.assertRegisterIpAllowed(ip));
    }
}