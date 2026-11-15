package com.locallife.order.mq;

import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 超时关单消费者。
 * <p>
 * 三条规矩：
 * <ol>
 *   <li>订单不存在、状态已经不是待支付 → 直接返回（ACK）。这是幂等，不是失败，绝不能重试；</li>
 *   <li>消息比截止时间早到（时钟偏差 / 截止时间被改过）→ 按剩余时间再投一条，不在这里自旋；</li>
 *   <li>抛异常 → RocketMQ 自动重试，超过上限进死信队列，交给兜底扫描和人工。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = "${order.timeout-topic:order-timeout}",
        consumerGroup = "${rocketmq.order-timeout-group:G-order-timeout}",
        selectorExpression = "${order.timeout-tag:close}",
        consumeThreadNumber = 4)
public class OrderTimeoutListener implements RocketMQListener<String> {

    private final OrderService orderService;
    private final OrderTimeoutPublisher publisher;

    @Override
    public void onMessage(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            log.warn("[超时关单] 收到空消息，忽略");
            return;
        }

        Order order = orderService.findByOrderNo(orderNo);
        if (order == null) {
            log.warn("[超时关单] 订单不存在，忽略 orderNo={}", orderNo);
            return;
        }
        if (order.getStatus() == null || order.getStatus() != Order.WAIT_PAY) {
            // 已支付 / 已取消 / 已关单：重复投递或用户抢先一步，都是正常结局
            return;
        }
        if (order.getPayDeadline() != null
                && LocalDateTime.now().isBefore(order.getPayDeadline().minusSeconds(1))) {
            log.info("[超时关单] 还没到截止时间，按剩余时间重投 orderNo={} deadline={}",
                    orderNo, order.getPayDeadline());
            publisher.scheduleClose(order);
            return;
        }

        boolean closed = orderService.closeExpired(order);
        log.info("[超时关单] orderNo={} 关闭={}", orderNo, closed);
    }
}
