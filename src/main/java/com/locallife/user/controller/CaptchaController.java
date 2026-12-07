package com.locallife.user.controller;

import cloud.tianai.captcha.validator.common.model.dto.ImageCaptchaTrack;
import com.locallife.auth.captcha.SliderCaptchaService;
import com.locallife.common.api.R;
import com.locallife.common.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 滑块验证码：出题与校验。
 * <p>
 * 校验通过后返回一次性的 {@code passToken}，登录/发码接口用它证明「人已经过了滑块」。
 * 这里只做协议适配（前端轨迹 → 验证码库的 {@link ImageCaptchaTrack}），
 * 出题、校验与 token 的存储都在 {@link SliderCaptchaService}。
 * <p>
 * {@code /api/auth/**} 是公开路径，未登录也能取验证码。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class CaptchaController {

    private final SliderCaptchaService sliderCaptchaService;
    private final ClientIpResolver clientIpResolver;

    public record TrackPoint(@NotNull Float x, Float y, Float t) {}

    /**
     * 关键：必须带 trackList。
     * 库里的校验算的是 (末点x − 首点x) / 底图宽，不是直接读 left。
     */
    public record SliderVerifyReq(
            @NotBlank String captchaId,
            @NotEmpty(message = "缺少滑动轨迹") List<TrackPoint> trackList,
            @NotNull Integer bgImageWidth,
            @NotNull Integer bgImageHeight,
            @NotNull Integer templateImageWidth,
            @NotNull Integer templateImageHeight) {}

    @GetMapping("/captcha/slider")
    public R<SliderCaptchaService.Slider> slider(HttpServletRequest request) {
        return R.ok(sliderCaptchaService.generate(clientIpResolver.resolve(request)));
    }

    @PostMapping("/captcha/slider/verify")
    public R<Map<String, String>> verifySlider(@RequestBody @Valid SliderVerifyReq req,
                                               HttpServletRequest request) {
        ImageCaptchaTrack track = new ImageCaptchaTrack();
        track.setBgImageWidth(req.bgImageWidth());
        track.setBgImageHeight(req.bgImageHeight());
        track.setTemplateImageWidth(req.templateImageWidth());
        track.setTemplateImageHeight(req.templateImageHeight());
        track.setStartTime(new Date(System.currentTimeMillis() - 1500));
        track.setStopTime(new Date());

        List<ImageCaptchaTrack.Track> points = new ArrayList<>();
        for (TrackPoint p : req.trackList()) {
            ImageCaptchaTrack.Track t = new ImageCaptchaTrack.Track();
            t.setX(p.x());
            t.setY(p.y() == null ? 0f : p.y());
            t.setT(p.t() == null ? 0f : p.t());
            t.setType("move");
            points.add(t);
        }
        track.setTrackList(points);

        String passToken = sliderCaptchaService.verify(clientIpResolver.resolve(request), track, req.captchaId());
        Map<String, String> data = new LinkedHashMap<>();
        data.put("passToken", passToken);
        return R.ok(data);
    }
}
