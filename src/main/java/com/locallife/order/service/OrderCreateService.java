package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mq.OrderTimeoutPublisher;
import com.locallife.order.support.OrderIdempotencyCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * 下单入口：Redis 查结果 → 缓存未命中查库 → 请求认领 → 用户锁与待支付上限 → 事务下单。
 * <p>
 * 为什么要单独一个 bean：如果在 {@code OrderService} 里自己调自己，
 * 事务代理不生效（自调用不走代理），{@code @Transactional} 会静默失效。
 * <p>
 * HTTP 请求频控在 AuthInterceptor 验签后、UserGuard 查库前执行，包含幂等重试。
 * Redis 读取、认领及用户锁获取失败时，暂时拒绝新下单。已提交订单的缓存回填失败仅记录日志，
 * 处理中短租期到期后可从数据库找回原单。数据库联合唯一键继续限制重复落单。
 * 用户锁覆盖待支付计数和事务提交，持锁时由 Redisson 看门狗续期，finally 释放。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    private static final String PENDING_LOCK_PREFIX = "lock:order:pending:";

    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final OrderIdempotencyCache idempotency;
    private final OrderTimeoutPublisher timeoutPublisher;
    private final RedissonClient redisson;

    @Value("${abuse.pending-orders.max:3}")
    private int maxPendingOrders;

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
                ? null : idempotency.key(userId, requestId);

        // 1. 先读 Redis。处理中直接返回提示，已完成按订单号读取原单。
        if (key != null) {
            Order cached = cachedOrder(userId, key);
            if (cached != null) {
                requireExpected(expected, cached);
                return cached;
            }

            // 2. 缓存未命中才读持久幂等键，找到原单后尝试重建缓存。
            Order existing = findOrderByRequest(userId, requestId);
            if (existing != null) {
                requireExpected(expected, existing);
                markDone(existing);
                log.info("[下单幂等] requestId 已存在，直接返回 orderNo={}", existing.getOrderNo());
                return existing;
            }
        }

        // 3. 查空后仍须原子认领。唯一 owner 用于失败时只清理本次认领。
        String owner = OrderIdempotencyCache.PENDING + ":" + UUID.randomUUID();
        if (key != null && !claim(key, owner)) {
            Order cached = cachedOrder(userId, key);
            if (cached == null) throw processing();
            requireExpected(expected, cached);
            return cached;
        }

        try {
            // 4. 按用户加锁后检查待支付订单数，保护计数到事务提交的整个临界区。
            // 不等待竞争者释放锁，省略固定租期以启用看门狗续期。
            RLock lock = redisson.getLock(PENDING_LOCK_PREFIX + userId);
            requirePendingOrderLock(lock);
            Order order;
            try {
                requirePendingOrdersBelow(userId);

                // 5. 在同一事务里扣库存、锁券并创建订单；唯一键冲突时回滚后找回原单。
                order = createWithDuplicateFallback(
                        userId, productId, quantity, userCouponId, requestId, expected);
                if (key != null) markDone(order);
            } finally {
                unlockPendingOrderLock(lock);
            }

            // 6. 提交事务并释放用户锁后安排超时关单，到期时仍待支付才关单。
            // 发布器处理发送异常，漏发的订单由定时扫描兜底。
            timeoutPublisher.scheduleClose(order);
            return order;
        } catch (RuntimeException e) {
            // 这次没下成，把认领还回去，让用户能用同一个 requestId 重试
            if (key != null) release(key, owner);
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

    private void requirePendingOrderLock(RLock lock) {
        try {
            if (lock.tryLock()) return;
        } catch (RedisException e) {
            log.warn("[下单锁] Redis 不可用，暂时拒绝下单 key={}", lock.getName(), e);
            throw unavailable();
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
     * 不能靠这里再查一次。用户锁获取发生 Redis 异常时，本次新下单会被拒绝。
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

    private boolean claim(String key, String owner) {
        try {
            return idempotency.claim(key, owner);
        } catch (RuntimeException e) {
            log.warn("[下单幂等] 认领失败，暂时拒绝下单 key={}", key, e);
            throw unavailable();
        }
    }

    /** 缓存未命中返回 null；PENDING 直接结束请求，避免重复请求进入查单路径。 */
    private Order cachedOrder(Long userId, String key) {
        String value;
        try {
            value = idempotency.read(key);
        } catch (RuntimeException e) {
            log.warn("[下单幂等] 读取失败，暂时拒绝下单 key={}", key, e);
            throw unavailable();
        }
        if (value == null) return null;
        if (idempotency.isPending(value)) throw processing();

        Order done = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, value)
                .eq(Order::getUserId, userId));
        if (done != null) return done;
        // 订单被删除或缓存内容失效时，只删除刚才读取的状态，再回到持久查单。
        release(key, value);
        return null;
    }

    private BizException processing() {
        return new BizException(ResultCode.BIZ_ERROR, "订单正在处理中，请勿重复提交");
    }

    private BizException unavailable() {
        return new BizException(ResultCode.SYSTEM_ERROR, "下单服务暂不可用，请稍后重试");
    }

    private void markDone(Order order) {
        try {
            idempotency.complete(order.getUserId(), order.getRequestId(), order.getOrderNo());
        } catch (RuntimeException e) {
            // 数据库已提交，等待短认领过期后由查单重建缓存，异步补偿也可写入同一映射。
            log.warn("[下单幂等] 订单已创建但缓存回填失败 orderNo={}", order.getOrderNo(), e);
        }
    }

    private void release(String key, String expected) {
        try {
            idempotency.release(key, expected);
        } catch (RuntimeException e) {
            // 别让清理失败的异常盖掉真正的业务异常
            log.warn("幂等键释放失败 key={}", key, e);
        }
    }
}
