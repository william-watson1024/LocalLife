package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 下单的用户级互斥：用户锁 + 待支付上限。
 * <p>
 * 先查后插之间没有行锁：两个并发请求可以同时读到 2 笔、各自插入，最后挂 4 笔。
 * 串行化靠 {@code lock:order:pending:{userId}} 这把用户锁，不能靠「再查一次」。
 * 持锁时由 Redisson 看门狗续期，finally 释放；Redis 不可用时暂时拒绝新下单。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderPendingGuard {

    private static final String PENDING_LOCK_PREFIX = "lock:order:pending:";

    private final RedissonClient redisson;
    private final OrderMapper orderMapper;

    @Value("${abuse.pending-orders.max:3}")
    private int maxPendingOrders;

    /** 持用户锁执行一段必须串行的下单动作；返回值就是动作产生的订单。 */
    public Order withUserLock(Long userId, LockedWork work) {
        RLock lock = redisson.getLock(PENDING_LOCK_PREFIX + userId);
        requirePendingOrderLock(lock);
        try {
            return work.run();
        } finally {
            unlockPendingOrderLock(lock);
        }
    }

    /**
     * 待支付上限：防「先把库存占住再说」。
     * <p>
     * 只数 {@code status = 10}，不排除已经过了 {@code pay_deadline} 的——那种单还占着库存，
     * 在关单事务跑完之前不该放行。代价是 MQ / 兜底扫描慢的几秒到几分钟里，本人会被一起挡住，
     * 这是刻意的取舍：宁可让本人多等一会儿，也不让「占库存」的成本变低。
     * <p>
     * <b>调用方必须已经持有 {@code lock:order:pending:{userId}}</b>。
     */
    public void requirePendingOrdersBelow(Long userId) {
        if (maxPendingOrders <= 0) {
            return;
        }
        Long pending = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getStatus, Order.WAIT_PAY));
        if (pending != null && pending >= maxPendingOrders) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "最多同时保留 " + maxPendingOrders + " 笔待支付订单，请先支付或取消");
        }
    }

    private void requirePendingOrderLock(RLock lock) {
        try {
            if (lock.tryLock()) {
                return;
            }
        } catch (RedisException e) {
            log.warn("[下单锁] Redis 不可用，暂时拒绝下单 key={}", lock.getName(), e);
            throw OrderIdempotencyGuard.unavailable();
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

    /** 持锁执行的下单动作；两条下单路径都返回最终订单。 */
    @FunctionalInterface
    public interface LockedWork {
        Order run();
    }
}
