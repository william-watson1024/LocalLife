package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.mq.OrderTimeoutPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 订单落库之后的收尾：登记单号索引、回填幂等结果、确认库存、安排超时关单。
 * <p>
 * 这些动作失败都不应改变下单结果：索引/幂等缓存失败只影响下次找回，库存确认与超时消息
 * 分别由预占表和兜底扫描兜底。顺序上「仍在用户锁内」的动作和「锁已释放」的动作分开，
 * 保持改造前的提交/释放时序不变。
 */
@Service
@RequiredArgsConstructor
public class OrderFulfillmentService {

    private final InventoryService inventoryService;
    private final OrderTimeoutPublisher timeoutPublisher;
    private final OrderUserIndex orderUserIndex;
    private final OrderIdempotencyGuard idempotencyGuard;
    private final OrderQueryService orderQueryService;

    /** 订单已落库、仍持用户锁：登记单号 -> user_id 索引并回填幂等结果。 */
    public void afterLocked(Order order, OrderIdempotencyGuard.Start start) {
        // 订单号 -> user_id 索引：支付回调、退款、关单只有单号，靠它找回分片键
        orderUserIndex.remember(order.getOrderNo(), order.getUserId());
        idempotencyGuard.complete(start.token(), order);
    }

    /**
     * 事务已提交、用户锁已释放：确认库存、安排超时关单。
     * 到期时仍待支付才关单；发布器处理发送异常，漏发的订单由定时扫描兜底。
     */
    public void afterUnlock(Order order) {
        inventoryService.confirm(order.getOrderNo());
        timeoutPublisher.scheduleClose(order);
    }

    /** 返回给调用方的订单视图：补上解析后的明细。 */
    public Order withItems(Order order) {
        return orderQueryService.withItems(order);
    }
}
