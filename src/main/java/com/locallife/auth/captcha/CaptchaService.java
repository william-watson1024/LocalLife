package com.locallife.auth.captcha;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CaptchaService {

    /** 去掉 0/O、1/I/L 这些肉眼易混的字符 */
    private static final String CHARS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RND = new SecureRandom();

    private final StringRedisTemplate redis;
    private final RedisScript<Long> incrWithTtl;

    @Value("${sms.captcha-ttl-seconds:120}")
    private long ttlSeconds;

    @Value("${sms.captcha-ip-limit:30}")
    private int ipLimit;

    public record Captcha(String captchaId, String image) {}

    public Captcha generate(String ip) {
        String ipKey = "captcha:ip:" + ip;
        Long hits = redis.execute(incrWithTtl, List.of(ipKey), String.valueOf(60));
        if (hits != null && hits > ipLimit) {
            throw new BizException(ResultCode.BIZ_ERROR, "验证码获取过于频繁，请稍后再试");
        }

        String code = randomCode(4);
        String id = UUID.randomUUID().toString().replace("-", "");
        redis.opsForValue().set("captcha:" + id, code, Duration.ofSeconds(ttlSeconds));

        return new Captcha(id, "data:image/png;base64," + render(code));
    }

    /**
     * 一次性：无论对错，校验后立刻删除。
     * 否则攻击者可以拿同一张图慢慢试，人机验证就形同虚设。
     */
    public void verify(String captchaId, String input) {
        if (captchaId == null || captchaId.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请先获取图形验证码");
        }
        String key = "captcha:" + captchaId;
        String expected = redis.opsForValue().get(key);
        redis.delete(key);

        if (expected == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "图形验证码已过期，请刷新");
        }
        if (input == null || !expected.equalsIgnoreCase(input.trim())) {
            throw new BizException(ResultCode.BIZ_ERROR, "图形验证码错误");
        }
    }

    private String randomCode(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(CHARS.charAt(RND.nextInt(CHARS.length())));
        }
        return sb.toString();
    }

    private String render(String code) {
        int w = 120, h = 40;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g.setPaint(new GradientPaint(0, 0, new Color(14, 14, 18), w, h, new Color(38, 32, 18)));
        g.fillRect(0, 0, w, h);

        g.setStroke(new BasicStroke(1.2f));
        for (int i = 0; i < 4; i++) {
            g.setColor(new Color(201, 162, 39, 55 + RND.nextInt(40)));
            g.drawLine(RND.nextInt(w), RND.nextInt(h), RND.nextInt(w), RND.nextInt(h));
        }

        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
        for (int i = 0; i < code.length(); i++) {
            AffineTransform old = g.getTransform();
            double angle = (RND.nextDouble() - 0.5) * 0.55;
            g.rotate(angle, 20 + i * 25, 28);
            g.setColor(new Color(232 - RND.nextInt(30), 200 - RND.nextInt(40), 120 + RND.nextInt(60)));
            g.drawString(String.valueOf(code.charAt(i)), 14 + i * 25, 30);
            g.setTransform(old);
        }

        for (int i = 0; i < 60; i++) {
            g.setColor(new Color(201, 162, 39, 30 + RND.nextInt(50)));
            g.fillRect(RND.nextInt(w), RND.nextInt(h), 1, 1);
        }

        g.dispose();

        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "验证码生成失败");
        }
    }
}