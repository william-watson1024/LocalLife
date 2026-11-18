package com.locallife.common.security;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 写接口的频控闸门。
 * <p>
 * 只做一件最朴素的事：按「动作 + 主体」在 Redis 里计一个固定窗口的计数器，
 * 超过阈值就返回 429。复用登录限流那套 {@code incr_with_ttl.lua}，
 * 不再引入新的中间件，也不碰业务表。
 * <p>
 * 三条刻意的取舍：
 * <ul>
 *   <li><b>先计数、后判断</b>：失败的下单也算一次。限流防的是「刷」，不是「成功」；
 *       只数成功的话，用不存在的商品反复打就能无限次穿透到数据库。</li>
 *   <li><b>固定窗口</b>：从窗口内第一次请求开始计时，实现最简单。边界上最多放过 2 倍流量，
 *       对「10 次/分钟」这个量级足够了；要平滑再换滑动窗口或令牌桶。</li>
 *   <li><b>Redis 挂了放行</b>：限流是防刷的附加层，不该成为下单/领券的前置依赖。
 *       挂掉时只记 warn，业务照常；风险是这期间频控失效，由日志兜底。</li>
 * </ul>
 * 幂等重试不占额度：下单侧先做 claim/replay，命中已有订单时根本走不到这里。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AbuseGuard {

    private final StringRedisTemplate redis;
    private final RedisScript<Long> incrWithTtl;

    @Value("${abuse.order-create.max:10}")
    private int orderCreateMax;
    @Value("${abuse.order-create.window-seconds:60}")
    private long orderCreateWindow;

    @Value("${abuse.coupon-receive.max:5}")
    private int couponReceiveMax;
    @Value("${abuse.coupon-receive.window-seconds:60}")
    private long couponReceiveWindow;

    /** 下单：默认 10 次/分钟/用户 */
    public void checkOrderCreate(Long userId) {
        hit("order:create", userId, orderCreateMax, orderCreateWindow, "下单过于频繁，请 %d 秒后再试");
    }

    /** 领券：默认 5 次/分钟/用户 */
    public void checkCouponReceive(Long userId) {
        hit("coupon:receive", userId, couponReceiveMax, couponReceiveWindow, "领取过于频繁，请 %d 秒后再试");
    }

    private void hit(String bucket, Long subject, int max, long windowSeconds, String message) {
        // 阈值配成 0 或负数等于关闭这条限流
        if (max <= 0 || subject == null) return;

        String key = "abuse:" + bucket + ":" + subject;
        long current;
        try {
            Long count = redis.execute(incrWithTtl, List.of(key), String.valueOf(windowSeconds));
            current = count == null ? 0 : count;
        } catch (RuntimeException e) {
            log.warn("[防刷] Redis 不可用，本次跳过限流 bucket={} subject={}", bucket, subject, e);
            return;
        }

        if (current <= max) return;
        long wait = remainingSeconds(key, windowSeconds);
        throw new BizException(ResultCode.TOO_MANY_REQUESTS, String.format(message, wait));
    }

    /** 告诉用户还要等多久，比一句「太频繁」有用；TTL 拿不到就按整个窗口算。 */
    private long remainingSeconds(String key, long fallback) {
        try {
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            return ttl == null || ttl < 0 ? fallback : ttl;
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
