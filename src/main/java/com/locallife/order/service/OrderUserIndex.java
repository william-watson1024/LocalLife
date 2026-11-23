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
 * 新订单在 Redis 索引缺失时按尾基因查回用户；没有基因的历史单保留只读探测。
 * 加锁读取始终使用用户分片键。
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

    /** 订单落库后记一笔映射。写入失败时可按单号查询。 */
    public void remember(String orderNo, Long userId) {
        if (orderNo == null || userId == null) return;
        try {
            redis.opsForValue().set(PREFIX + orderNo, String.valueOf(userId), TTL);
        } catch (RuntimeException e) {
            log.warn("[订单索引] 写入失败，后续按单号查询 orderNo={}", orderNo, e);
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
            log.warn("[订单索引] 读取失败，按单号查询 orderNo={}", orderNo, e);
        }
        Order probe = orderMapper.selectByOrderNoWithoutUser(orderNo);
        if (probe == null) return null;
        remember(orderNo, probe.getUserId());
        return probe.getUserId();
    }
}
