package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderIdempotencyCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 下单幂等：requestId 归一化、Redis 认领/回填/释放，以及认领后按订单号找回已落库的原单。
 * <p>
 * 把这块从 {@link OrderCreateService} 拆出来，是因为它的失败语义和下单主流程不同：
 * Redis 读/认领失败要「暂时拒绝下单」，已提交订单的缓存回填失败却只能记日志。
 * 收在一个协作类里，主流程只管顺序，不用重复这些 catch。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderIdempotencyGuard {

    private final OrderIdempotencyCache idempotency;
    private final OrderMapper orderMapper;
    private final OrderQueryService orderQueryService;

    /** 一次请求的幂等上下文：canonical requestId、Redis key、本次认领的 owner。 */
    public record Token(String requestId, String key, String owner) {}

    /** 一次请求的幂等起点：{@code completed} 非空表示已存在原单，直接返回。 */
    public record Start(Token token, Order completed) {}

    /**
     * 幂等起手：先看 Redis 是否已有结果；没有则原子认领，认领失败说明另一个请求在跑，
     * 再读一次缓存，确实没有才按「处理中」拒绝。缓存未命中直接认领，正常新单不预查持久幂等键。
     * <p>
     * 命中原单时还会校验用户确认的金额，和落单事务里的校验口径一致。
     */
    public Start begin(Long userId, String requestId, OrderService.AmountSnapshot expected) {
        Token token = begin(userId, requestId);
        Order completed = completedOrder(userId, token, expected);
        if (completed != null) {
            return new Start(token, completed);
        }
        if (token.key() != null && !claim(token)) {
            Order claimed = completedOrder(userId, token, expected);
            if (claimed == null) {
                throw processing();
            }
            return new Start(token, claimed);
        }
        return new Start(token, null);
    }

    /**
     * 归一化 requestId 并生成认领上下文；没传 requestId 时 key/owner 为 null。
     * 必须在写 Redis 和 MySQL 之前统一成 canonical 小写，否则大小写变化会被当成新请求重复预扣。
     */
    private Token begin(Long userId, String requestId) {
        CanonicalId canonical = CanonicalIds.optional(requestId, "requestId");
        if (canonical == null) {
            return new Token(null, null, null);
        }
        return new Token(canonical.value(), idempotency.key(userId, canonical),
                OrderIdempotencyCache.PENDING + ":" + UUID.randomUUID());
    }

    /** 原子认领；Redis 不可用时暂时拒绝下单，不把异常原样抛给调用方。 */
    public boolean claim(Token token) {
        try {
            return idempotency.claim(token.key(), token.owner());
        } catch (RuntimeException e) {
            log.warn("[下单幂等] 认领失败，暂时拒绝下单 key={}", token.key(), e);
            throw unavailable();
        }
    }

    /** 缓存未命中返回 null；PENDING 直接结束请求，避免重复请求进入查单路径。 */
    public Order cachedOrder(Long userId, String key) {
        if (key == null) {
            return null;
        }
        String value;
        try {
            value = idempotency.read(key);
        } catch (RuntimeException e) {
            log.warn("[下单幂等] 读取失败，暂时拒绝下单 key={}", key, e);
            throw unavailable();
        }
        if (value == null) {
            return null;
        }
        if (idempotency.isPending(value)) {
            throw processing();
        }
        Order done = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, value)
                .eq(Order::getUserId, userId));
        if (done != null) {
            return done;
        }
        // 订单被删除或缓存内容失效时，只删除刚才读取的状态，再进入认领与执行路径。
        release(key, value);
        return null;
    }

    /** 订单已提交后回填缓存；失败不改变下单结果，短认领过期后会通过查单重建。 */
    public void complete(Token token, Order order) {
        if (token.key() == null) {
            return;
        }
        try {
            idempotency.complete(order.getUserId(),
                    CanonicalId.of(order.getRequestId()), order.getOrderNo());
        } catch (RuntimeException e) {
            // 数据库已提交，保留成功结果；短认领过期后，重试通过查单找回并重建缓存。
            log.warn("[下单幂等] 订单已创建但缓存回填失败 orderNo={}", order.getOrderNo(), e);
        }
    }

    /** 本次下单失败，把认领还回去，让用户能用同一个 requestId 重试。 */
    public void release(Token token) {
        if (token.key() == null) {
            return;
        }
        release(token.key(), token.owner());
    }

    private void release(String key, String expected) {
        try {
            idempotency.release(key, expected);
        } catch (RuntimeException e) {
            // 别让清理失败的异常盖掉真正的业务异常
            log.warn("幂等键释放失败 key={}", key, e);
        }
    }

    private Order completedOrder(Long userId, Token token, OrderService.AmountSnapshot expected) {
        Order cached = cachedOrder(userId, token.key());
        if (cached == null) {
            return null;
        }
        OrderPricingService.requireExpectedAmounts(expected, cached.getOriginalAmount(),
                cached.getDiscountAmount(), cached.getPayAmount());
        return orderQueryService.withItems(cached);
    }

    public static BizException processing() {
        return new BizException(ResultCode.BIZ_ERROR, "订单正在处理中，请勿重复提交");
    }

    static BizException unavailable() {
        return new BizException(ResultCode.SYSTEM_ERROR, "下单服务暂不可用，请稍后重试");
    }
}
