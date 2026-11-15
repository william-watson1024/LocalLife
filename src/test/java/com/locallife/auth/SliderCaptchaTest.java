package com.locallife.auth;

import cloud.tianai.captcha.application.ImageCaptchaApplication;
import cloud.tianai.captcha.common.AnyMap;
import cloud.tianai.captcha.validator.common.model.dto.ImageCaptchaTrack;
import com.locallife.auth.captcha.SliderCaptchaService;
import com.locallife.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class SliderCaptchaTest {

    @Autowired
    SliderCaptchaService sliderCaptchaService;

    @Autowired
    ImageCaptchaApplication captchaApplication;

    @Autowired
    StringRedisTemplate redis;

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
        // 库里的校验要求有轨迹点，没有会直接判失败
        java.util.List<ImageCaptchaTrack.Track> tracks = new java.util.ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            ImageCaptchaTrack.Track pt = new ImageCaptchaTrack.Track();
            pt.setX((float) left * i / 10);   // 首点 0，末点 left：库里算的是 lastX - firstX
            pt.setY(0f);
            pt.setT((float) i * 100);
            pt.setType("move");
            tracks.add(pt);
        }
        t.setTrackList(tracks);
        return t;
    }

    /** 从缓存里取出正确答案反推 left：库里的 percentage = left / 底图宽 */
    private int correctLeft(SliderCaptchaService.Slider s) {
        AnyMap cache = captchaApplication.getCacheStore().getCache("ll-captcha:" + s.captchaId());
        Float pct = (Float) cache.get("percentage");
        return Math.round(pct * s.bgWidth());
    }

    @Test
    @DisplayName("滑块答案存放在 Redis，带 TTL")
    void answerStoredInRedis() {
        SliderCaptchaService.Slider s = sliderCaptchaService.generate("127.0.0.1");
        String key = "captcha:store:ll-captcha:" + s.captchaId();

        assertTrue(redis.hasKey(key), "答案必须在 Redis 里，而不是进程内存");
        Long ttl = redis.getExpire(key, java.util.concurrent.TimeUnit.SECONDS);
        assertNotNull(ttl);
        assertTrue(ttl > 0 && ttl <= 120, "TTL 应在 120 秒内，实际=" + ttl);
        System.out.printf("%n[Redis] key=%s ttl=%ss%n", key, ttl);
    }

    @Test
    @DisplayName("滑到正确位置 → 拿到通行证")
    void correctPositionPasses() {
        SliderCaptchaService.Slider s = sliderCaptchaService.generate("127.0.0.1");
        int left = correctLeft(s);
        System.out.printf("底图 %dx%d  滑块宽 %d  正确答案 left=%d%n",
                s.bgWidth(), s.bgHeight(), s.tplWidth(), left);

        String token = sliderCaptchaService.verify("127.0.0.1", trackFor(s, left), s.captchaId());
        assertNotNull(token);
        System.out.println("passToken = " + token);
    }

    @Test
    @DisplayName("滑错位置 → 拒绝，且该验证码不能再复用")
    void wrongPositionRejected() {
        SliderCaptchaService.Slider s = sliderCaptchaService.generate("127.0.0.1");
        int left = correctLeft(s);

        assertThrows(BizException.class,
                () -> sliderCaptchaService.verify("127.0.0.1", trackFor(s, Math.max(0, left - 120)), s.captchaId()));

        // 一次性：失败后同样的 captchaId 也不能再通过
        assertThrows(BizException.class,
                () -> sliderCaptchaService.verify("127.0.0.1", trackFor(s, left), s.captchaId()));
    }

    @Test
    @DisplayName("通行证只能用一次，且绑定 IP")
    void passTokenSingleUse() {
        SliderCaptchaService.Slider s = sliderCaptchaService.generate("127.0.0.1");
        int left = correctLeft(s);
        String token = sliderCaptchaService.verify("127.0.0.1", trackFor(s, left), s.captchaId());

        assertThrows(BizException.class, () -> sliderCaptchaService.consumePassToken(token, "10.0.0.9"));
        sliderCaptchaService.consumePassToken(token, "127.0.0.1");
        assertThrows(BizException.class, () -> sliderCaptchaService.consumePassToken(token, "127.0.0.1"));
    }
}