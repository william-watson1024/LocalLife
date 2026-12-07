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
 * 计数与故障策略：
 * <ul>
 *   <li><b>先计数、后判断</b>：失败的下单也算一次。限流防的是「刷」，不是「成功」；
 *       只数成功的话，用不存在的商品反复打就能无限次穿透到数据库。</li>
 *   <li><b>固定窗口</b>：从窗口内第一次请求开始计时，实现最简单。边界上最多放过 2 倍流量，
 *       对「10 次/分钟」这个量级足够了；要平滑再换滑动窗口或令牌桶。</li>
 *   <li><b>下单限流故障时拒绝</b>：它在 JWT 验签之后、用户状态查库之前执行，
 *       Redis 异常时停止当前下单请求，避免失去入口限制后继续消耗数据库。</li>
 *   <li><b>领券限流故障时放行</b>：沿用领券入口现有的降级策略。</li>
 * </ul>
 * 下单配额覆盖所有进入该接口的已验签请求，包括幂等回放和处理中重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AbuseGuard {

    /** Redis 故障且规则要求拒绝时的统一兜底文案。 */
    private static final String DEFAULT_FAILURE_MESSAGE = "服务暂不可用，请稍后重试";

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

    @Value("${abuse.coupon-seckill.max:10}")
    private int couponSeckillMax;
    @Value("${abuse.coupon-seckill.window-seconds:60}")
    private long couponSeckillWindow;

    /** 下单接口请求：默认 10 次/分钟/用户，在账号状态查库之前执行。 */
    public void checkOrderCreate(Long userId) {
        hit(new AbuseRule("order:create", orderCreateMax, orderCreateWindow,
                "下单请求过于频繁，请 %d 秒后再试", true,
                "下单服务暂不可用，请稍后重试"), userId);
    }

    /** 领券：默认 5 次/分钟/用户 */
    public void checkCouponReceive(Long userId) {
        hit(new AbuseRule("coupon:receive", couponReceiveMax, couponReceiveWindow,
                "领取过于频繁，请 %d 秒后再试", false, null), userId);
    }

    /** 秒杀：默认 10 次/分钟/用户；Redis 故障时拒绝，避免绕过预扣直接打 DB。 */
    public void checkCouponSeckill(Long userId) {
        hit(new AbuseRule("coupon:seckill", couponSeckillMax, couponSeckillWindow,
                "抢购过于频繁，请 %d 秒后再试", true,
                "秒杀服务暂不可用，请稍后再试"), userId);
    }

    private void hit(AbuseRule rule, Long subject) {
        // 阈值配成 0 或负数等于关闭这条限流
        if (rule.disabled() || subject == null) return;

        String key = "abuse:" + rule.bucket() + ":" + subject;
        Long current = countRequest(rule, key, subject);
        // Redis 故障且规则允许放行时，countRequest 返回 null
        if (current == null) return;

        if (current <= rule.max()) return;
        long wait = remainingSeconds(key, rule.windowSeconds());
        throw new BizException(ResultCode.TOO_MANY_REQUESTS, String.format(rule.message(), wait));
    }

    /**
     * 计一次请求，返回窗口内的累计次数；Redis 异常时按规则策略处理：
     * 要求拒绝的规则直接抛 {@link BizException}，允许放行的规则返回 {@code null}。
     */
    private Long countRequest(AbuseRule rule, String key, Long subject) {
        try {
            Long count = redis.execute(incrWithTtl, List.of(key), String.valueOf(rule.windowSeconds()));
            if (count == null) throw new IllegalStateException("限流脚本未返回计数");
            return count;
        } catch (RuntimeException e) {
            log.warn("[防刷] 计数失败 bucket={} subject={} rejectOnFailure={}",
                    rule.bucket(), subject, rule.rejectOnFailure(), e);
            if (rule.rejectOnFailure()) {
                throw new BizException(ResultCode.SYSTEM_ERROR, rule.failureMessageOrDefault());
            }
            return null;
        }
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

    /**
     * 一条限流规则：动作桶、阈值、窗口、超限文案与 Redis 故障策略。
     * 每次调用时用当前配置字段组装，配置刷新后立即生效。
     */
    private record AbuseRule(String bucket, int max, long windowSeconds, String message,
                             boolean rejectOnFailure, String failureMessage) {

        /** 阈值配成 0 或负数等于关闭这条限流。 */
        boolean disabled() {
            return max <= 0;
        }

        /** 故障拒绝时给用户的提示；规则没单独配置就用统一兜底文案。 */
        String failureMessageOrDefault() {
            return failureMessage == null ? DEFAULT_FAILURE_MESSAGE : failureMessage;
        }
    }
}
