package com.locallife.auth.captcha;

import cloud.tianai.captcha.application.CaptchaImageType;
import cloud.tianai.captcha.application.ImageCaptchaApplication;
import cloud.tianai.captcha.application.vo.CaptchaResponse;
import cloud.tianai.captcha.application.vo.ImageCaptchaVO;
import cloud.tianai.captcha.common.response.ApiResponse;
import cloud.tianai.captcha.validator.common.model.dto.ImageCaptchaTrack;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class SliderCaptchaService {

    private final ImageCaptchaApplication captchaApplication;
    private final StringRedisTemplate redis;
    private final RedisScript<Long> incrWithTtl;
    private final RedisScript<Long> sliderConsume;

    @Value("${sms.captcha-ip-limit:30}")
    private int ipLimit;

    @Value("${sms.pass-token-ttl-seconds:300}")
    private long passTokenTtl;

    public record Slider(String captchaId, String backgroundImage, String templateImage,
                         Integer bgWidth, Integer bgHeight, Integer tplWidth, Integer tplHeight) {}

    public Slider generate(String ip) {
        String ipKey = "captcha:ip:" + ip;
        Long hits = redis.execute(incrWithTtl, List.of(ipKey), String.valueOf(60));
        if (hits != null && hits > ipLimit) {
            throw new BizException(ResultCode.BIZ_ERROR, "验证码获取过于频繁，请稍后再试");
        }

        CaptchaResponse<ImageCaptchaVO> response =
                captchaApplication.generateCaptcha("SLIDER", CaptchaImageType.JPEG_PNG);
        ImageCaptchaVO vo = response.getCaptcha();

        return new Slider(
                response.getId(),
                normalize(vo.getBackgroundImage()),
                normalize(vo.getTemplateImage()),
                vo.getBackgroundImageWidth(), vo.getBackgroundImageHeight(),
                vo.getTemplateImageWidth(), vo.getTemplateImageHeight());
    }

    /**
     * 校验通过后发一张一次性通行证，短信接口凭它放行。
     * 这样短信接口不需要知道滑块细节，凭证还能绑定 IP、限时、只能用一次。
     */
    public String verify(String ip, ImageCaptchaTrack track, String captchaId) {
        if (captchaId == null || captchaId.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "验证码标识缺失");
        }
        ApiResponse<?> result = captchaApplication.matching(captchaId, track);
        if (!result.isSuccess()) {
            throw new BizException(ResultCode.BIZ_ERROR, "滑块校验未通过：" + result.getMsg());
        }

        String token = UUID.randomUUID().toString().replace("-", "");
        redis.opsForValue().set("slider:pass:" + token, ip, Duration.ofSeconds(passTokenTtl));
        return token;
    }

    /**
     * 原子消费：GET + 比对 + DEL 在一个 Lua 脚本里完成。
     * 分成「先读后删」两步时，两个并发请求会同时读到非空值，双双放行。
     */
    public void consumePassToken(String token, String ip) {
        if (token == null || token.isBlank()) {
            throw new BizException(ResultCode.BIZ_ERROR, "请先完成滑块验证");
        }
        Long result = redis.execute(sliderConsume, List.of("slider:pass:" + token), ip);
        long code = result == null ? -1 : result;
        if (code == -1) {
            throw new BizException(ResultCode.BIZ_ERROR, "滑块验证已过期，请重新验证");
        }
        if (code == 0) {
            // IP 不匹配时不消费：否则别人拿着 token 乱试就能把本人的凭证烧掉
            throw new BizException(ResultCode.BIZ_ERROR, "滑块验证与当前网络不匹配");
        }
    }

    private String normalize(String image) {
        if (image == null) return null;
        if (image.startsWith("data:")) return image;
        return "data:image/png;base64," + image;
    }
}