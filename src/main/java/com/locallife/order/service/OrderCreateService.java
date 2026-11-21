package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.security.AbuseGuard;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mq.OrderTimeoutPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * 下单入口：幂等 → 防刷（频控 + 用户级锁 + 待支付上限）→ 真正下单，落库在 OrderService。
 * <p>
 * 为什么要单独一个 bean：如果在 {@code OrderService} 里自己调自己，
 * 事务代理不生效（自调用不走代理），{@code @Transactional} 会静默失效。
 * <p>
 * 幂等分成两层：
 * <ol>
 *   <li><b>orders.request_id 唯一索引（持久）</b>：先查库，有单直接返回；并发插入由唯一键兜底。
 *       响应丢失、Redis 丢 key、markDone 失败时，都能靠它找回同一张单。</li>
 *   <li><b>Redis claim/replay（短期）</b>：负责 in-flight 去重，避免两个请求同时打到数据库。</li>
 * </ol>
 * Redis 不可用时不再“降级为不幂等”：数据库唯一键仍然是最终保证，Redis 只影响并发体验。
 * <p>
 * 防刷的闸门顺序不能换：
 * <ol>
 *   <li><b>持久幂等查单</b>放最前面：同一个 requestId 的重试直接拿回原单，不占频控额度；</li>
 *   <li><b>Redis claim/replay</b>只负责 in-flight 去重；</li>
 *   <li><b>频控</b>只数「真的要新建」的请求，10 次/分钟/用户；</li>
 *   <li><b>用户级锁</b>把「数待支付 → 插单」串行化，同一用户同时只放一个请求进来；</li>
 *   <li><b>待支付上限</b>兜住「不停下单占库存」，最多同时挂 3 笔。</li>
 * </ol>
 * 后两道是配对的：没有锁，两个并发请求可以同时数到 2 笔、各自插入，最后挂 4 笔。
 * 持锁时由 Redisson 看门狗续期，正常路径在 finally 里释放。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    private static final String PENDING = "PENDING";
    private static final String PENDING_LOCK_PREFIX = "lock:order:pending:";

    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final StringRedisTemplate redis;
    private final OrderTimeoutPublisher timeoutPublisher;
    private final AbuseGuard abuseGuard;
    private final RedissonClient redisson;

    @Value("${order.idempotent-ttl-minutes:30}")
    private long idempotentTtlMinutes;

    @Value("${abuse.pending-orders.max:3}")
    private int maxPendingOrders;

    /** 这次请求对幂等键的处置结果 */
    private enum Claim {
        /** 认领成功，下单成功后要回写订单号 */
        HELD,
        /** 已经有一张单了，直接回放 */
        DONE,
        /** 没传 requestId，或 Redis 不可用，本次不做幂等 */
        SKIPPED
    }

    public Order create(Long userId, Long productId, Integer quantity, Long userCouponId,
                        String requestId) {
        return create(userId, productId, quantity, userCouponId, requestId, null);
    }

    /**
     * @param expected 用户确认时看到的金额；非空时 Service 会在落库事务里校验，
     *                 防止报价与建单之间改价。
     */
    public Order create(Long userId, Long productId, Integer quantity, Long userCouponId,
                        String requestId, OrderService.AmountSnapshot expected) {
        String key = (requestId == null || requestId.isBlank())
                ? null : "order:idem:" + userId + ":" + requestId;

        // 0. 先查持久幂等键：上次建单成功但响应丢失时，这里直接拿回原单。
        //    放在频控/待支付上限之前，重试不会被“最多 3 笔待支付”挡住。
        if (key != null) {
            Order existing = findOrderByRequest(userId, requestId);
            if (existing != null) {
                requireExpected(expected, existing);
                log.info("[下单幂等] requestId 已存在，直接返回 orderNo={}", existing.getOrderNo());
                return existing;
            }
        }

        // 1. Redis claim 只负责 in-flight 去重；DB 唯一键负责最终正确性。
        Claim claim = key == null ? Claim.SKIPPED : claim(key);
        if (claim == Claim.DONE) {
            Order replayed = replay(userId, key);
            requireExpected(expected, replayed);
            return replayed;
        }

        try {
            // 2. 限制用户短时间内尝试新建订单的次数，命中原订单的重试已提前返回。
            abuseGuard.checkOrderCreate(userId);

            // 3. 按用户加锁后检查待支付订单数，防止并发请求同时通过上限检查后各建一单。
            // 不等待竞争者释放锁，省略固定租期以启用看门狗续期。
            RLock lock = redisson.getLock(PENDING_LOCK_PREFIX + userId);
            boolean acquired = tryPendingOrderLock(lock);
            Order order;
            try {
                requirePendingOrdersBelow(userId);

                // 4. 在同一事务里扣库存、锁券并创建订单；并发撞唯一键时由 fallback 找回原单。
                order = createWithDuplicateFallback(
                        userId, productId, quantity, userCouponId, requestId, expected);
                if (claim == Claim.HELD) markDone(key, order.getOrderNo());
            } finally {
                if (acquired) unlockPendingOrderLock(lock);
            }

            // 5. 提交事务并释放用户锁后安排超时关单，到期时仍待支付才关单。
            // 发布器处理发送异常，漏发的订单由定时扫描兜底。
            timeoutPublisher.scheduleClose(order);
            return order;
        } catch (RuntimeException e) {
            // 这次没下成，把认领还回去，让用户能用同一个 requestId 重试
            if (claim == Claim.HELD) release(key);
            throw e;
        }
    }

    private void requireExpected(OrderService.AmountSnapshot expected, Order order) {
        OrderService.requireExpectedAmounts(expected, order.getOriginalAmount(),
                order.getDiscountAmount(), order.getPayAmount());
    }

    /**
     * 真正落库；并发下同一 requestId 可能撞唯一键，撞了就返回已有订单。
     * <p>
     * {@link OrderService} 的事务在异常抛出时已经回滚，这里再查不会读到未提交的数据。
     */
    private Order createWithDuplicateFallback(Long userId, Long productId, Integer quantity,
                                              Long userCouponId, String requestId,
                                              OrderService.AmountSnapshot expected) {
        try {
            return orderService.create(userId, productId, quantity, userCouponId,
                    requestId, expected);
        } catch (DuplicateKeyException e) {
            Order existing = findOrderByRequest(userId, requestId);
            if (existing != null) {
                requireExpected(expected, existing);
                log.info("[下单幂等] 唯一键命中，返回已有订单 orderNo={}", existing.getOrderNo());
                return existing;
            }
            throw e;
        }
    }

    /** 按 (user_id, request_id) 查单；requestId 为空时返回 null。走 uk_user_request。 */
    private Order findOrderByRequest(Long userId, String requestId) {
        if (!StringUtils.hasText(requestId)) {
            return null;
        }
        return orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getRequestId, requestId));
    }

    /**
     * 按幂等键查单。Agent 在“建单请求超时但可能已落库”时用它找回原单。
     * 只返回白名单字段，不带券码等敏感列。
     */
    public OrderRef findByRequest(Long userId, String requestId) {
        if (!StringUtils.hasText(requestId) || requestId.length() > 64) {
            throw new BizException(ResultCode.PARAM_ERROR, "幂等键不合法");
        }
        Order order = findOrderByRequest(userId, requestId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return new OrderRef(order.getOrderNo(), order.getStatus(), order.getProductId(),
                order.getQuantity(), order.getOriginalAmount(), order.getDiscountAmount(),
                order.getPayAmount());
    }

    /** 按 requestId 查单的返回体：只给找回订单所需字段。 */
    public record OrderRef(String orderNo, Integer status, Long productId, Integer quantity,
                           BigDecimal originalAmount, BigDecimal discountAmount,
                           BigDecimal payAmount) {}

    private boolean tryPendingOrderLock(RLock lock) {
        try {
            if (lock.tryLock()) return true;
        } catch (RedisException e) {
            log.warn("[下单锁] Redis 不可用，本次不串行化 key={}", lock.getName(), e);
            return false;
        }
        throw new BizException(ResultCode.BIZ_ERROR, "下单处理中，请稍后重试");
    }

    private void unlockPendingOrderLock(RLock lock) {
        try {
            lock.unlock();
        } catch (RedisException | IllegalMonitorStateException e) {
            log.warn("[下单锁] 释放失败 key={}", lock.getName(), e);
        }
    }

    /**
     * 待支付上限：防「先把库存占住再说」。
     * <p>
     * 只数 {@code status = 10}，不排除已经过了 {@code pay_deadline} 的——那种单还占着库存，
     * 在关单事务跑完之前不该放行。代价是 MQ / 兜底扫描慢的几秒到几分钟里，本人会被一起挡住，
     * 这是刻意的取舍：宁可让本人多等一会儿，也不让「占库存」的成本变低。
     * <p>
     * <b>调用方必须已经持有 {@code lock:order:pending:{userId}}</b>。先查后插之间没有行锁：
     * 两个并发请求可以同时读到 2 笔、各自插入，最后挂 4 笔。串行化靠外面那把用户级锁，
     * 不能靠这里再查一次。Redis 不可用时，这条上限会退化成「尽力而为」。
     */
    private void requirePendingOrdersBelow(Long userId) {
        if (maxPendingOrders <= 0) return;
        Long pending = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getStatus, Order.WAIT_PAY));
        if (pending != null && pending >= maxPendingOrders) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "最多同时保留 " + maxPendingOrders + " 笔待支付订单，请先支付或取消");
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
