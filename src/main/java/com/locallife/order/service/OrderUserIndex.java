package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 订单号 → user_id 的索引。
 * <p>
 * 订单按 {@code user_id} 分片，但支付回调、退款结算、超时关单手里只有订单号。
 * ShardingSphere 的标准分片算法只认一个分片列，不能「有单号走单号、有用户走用户」，
 * 所以这里在订单创建时把映射写进 Redis，缺的时候再用一次全分片只读探测补上。
 * <p>
 * 为什么不用映射表：一张和订单同量级的表，写它又要跨分片，成本比一次 Redis GET 高得多。
 * 为什么不让回调去广播加锁：64 个连接各持一把锁，等于自造死锁。
 * <p>
 * 过期时间与券码占位一致（7 天），远超订单的支付/退款窗口；过期后走探测兜底，只是慢一点。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderUserIndex {

    private static final String PREFIX = "order:user:";
    private static final Duration TTL = Duration.ofDays(7);

    private final StringRedisTemplate redis;
    private final OrderMapper orderMapper;

    /** 订单落库后记一笔映射。失败只记日志：探测兜底仍然能找到。 */
    public void remember(String orderNo, Long userId) {
        if (orderNo == null || userId == null) return;
        try {
            redis.opsForValue().set(PREFIX + orderNo, String.valueOf(userId), TTL);
        } catch (RuntimeException e) {
            log.warn("[订单索引] 写入失败，后续靠探测兜底 orderNo={}", orderNo, e);
        }
    }

    /**
     * 查订单号对应的 user_id。
     *
     * @return null 表示这张单不存在
     */
    public Long userIdOf(String orderNo) {
        try {
            String cached = redis.opsForValue().get(PREFIX + orderNo);
            if (cached != null) return Long.valueOf(cached);
        } catch (RuntimeException e) {
            log.warn("[订单索引] 读取失败，改走全分片探测 orderNo={}", orderNo, e);
        }
        Order probe = orderMapper.selectByOrderNoGlobal(orderNo);
        if (probe == null) return null;
        remember(orderNo, probe.getUserId());
        return probe.getUserId();
    }
}
