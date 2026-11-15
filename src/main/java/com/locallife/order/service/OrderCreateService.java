package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mq.OrderTimeoutPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 下单入口的幂等层，真正的下单在 {@link OrderService#create}。
 * <p>
 * 为什么要单独一个 bean：如果在 {@code OrderService} 里自己调自己，
 * 事务代理不生效（自调用不走代理），{@code @Transactional} 会静默失效。
 * <p>
 * 幂等键存在 Redis 而不是唯一索引上，是为了不改表：
 * 认领 → 下单 → 回写订单号；失败就删掉认领，否则同一个 requestId 会被锁到过期。
 * <p>
 * Redis 不可用时<b>降级为不幂等</b>，而不是让下单失败——订单的正确性由数据库和条件更新保证，
 * 幂等只负责「少出重复单」这一层体验，不该成为下单的前置依赖。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    private static final String PENDING = "PENDING";

    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final StringRedisTemplate redis;
    private final OrderTimeoutPublisher timeoutPublisher;

    @Value("${order.idempotent-ttl-minutes:30}")
    private long idempotentTtlMinutes;

    /** 这次请求对幂等键的处置结果 */
    private enum Claim {
        /** 认领成功，下单成功后要回写订单号 */
        HELD,
        /** 已经有一张单了，直接回放 */
        DONE,
        /** 没传 requestId，或 Redis 不可用，本次不做幂等 */
        SKIPPED
    }

    public Order create(Long userId, Long productId, Integer quantity, Long userCouponId, String requestId) {
        String key = (requestId == null || requestId.isBlank())
                ? null : "order:idem:" + userId + ":" + requestId;

        Claim claim = key == null ? Claim.SKIPPED : claim(key);
        if (claim == Claim.DONE) {
            return replay(userId, key);
        }

        try {
            Order order = orderService.create(userId, productId, quantity, userCouponId);
            if (claim == Claim.HELD) markDone(key, order.getOrderNo());
            // 走到这里事务已经提交（代理在 create 返回前提交），所以这才是「提交后发消息」。
            // 发送失败由发布器自己吞掉，绝不能反过来影响已经建好的订单。
            timeoutPublisher.scheduleClose(order);
            return order;
        } catch (RuntimeException e) {
            // 这次没下成，把认领还回去，让用户能用同一个 requestId 重试
            if (claim == Claim.HELD) release(key);
            throw e;
        }
    }

    private Claim claim(String key) {
        try {
            Boolean first = redis.opsForValue()
                    .setIfAbsent(key, PENDING, Duration.ofMinutes(idempotentTtlMinutes));
            return Boolean.TRUE.equals(first) ? Claim.HELD : Claim.DONE;
        } catch (RuntimeException e) {
            log.warn("幂等键不可用，本次下单降级为不幂等 key={}", key, e);
            return Claim.SKIPPED;
        }
    }

    /** 重复提交：已经有单就原样返回，还在处理中就让调用方稍后再来。 */
    private Order replay(Long userId, String key) {
        String value = redis.opsForValue().get(key);
        if (value != null && !PENDING.equals(value)) {
            Order done = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, value));
            if (done != null && done.getUserId().equals(userId)) return done;
        }
        throw new BizException(ResultCode.BIZ_ERROR, "订单正在处理中，请勿重复提交");
    }

    private void markDone(String key, String orderNo) {
        try {
            redis.opsForValue().set(key, orderNo, Duration.ofMinutes(idempotentTtlMinutes));
        } catch (RuntimeException e) {
            // 订单已经成了，这里写不进去只是让下一次重试认不出同一张单，不能反过来影响下单结果
            log.warn("订单已创建但幂等键回写失败 key={} orderNo={}", key, orderNo, e);
        }
    }

    private void release(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException e) {
            // 别让清理失败的异常盖掉真正的业务异常
            log.warn("幂等键释放失败 key={}", key, e);
        }
    }
}
