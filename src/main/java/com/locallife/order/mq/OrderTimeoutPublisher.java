package com.locallife.order.mq;

import com.locallife.order.entity.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.time.ZoneId;

/**
 * 投递「超时关单」消息。
 * <p>
 * 用 {@code syncSendDeliverTimeMills} 而不是延迟级别：5.x 的定时消息支持任意投递时刻，
 * 而 4.x 的 18 个固定级别里没有 15 分钟这一档。
 * <p>
 * 发送失败只记日志、不往上抛——订单已经建好了，不能因为消息发不出去让下单失败；
 * 漏掉的由兜底扫描补。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutPublisher {

    private final RocketMQTemplate rocketMQTemplate;

    @Value("${order.timeout-topic:order-timeout}")
    private String topic;

    @Value("${order.timeout-tag:close}")
    private String tag;

    @Value("${rocketmq.publish-enabled:true}")
    private boolean enabled;

    /** 必须在下单事务提交之后调用。 */
    public void scheduleClose(Order order) {
        if (!enabled) {
            log.debug("rocketmq.publish-enabled=false，跳过投递 orderNo={}", order.getOrderNo());
            return;
        }
        long deliverAt = order.getPayDeadline()
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

        Message<String> message = MessageBuilder.withPayload(order.getOrderNo())
                .setHeader(RocketMQHeaders.KEYS, order.getOrderNo())
                .build();

        try {
            rocketMQTemplate.syncSendDeliverTimeMills(topic + ":" + tag, message, deliverAt);
        } catch (RuntimeException e) {
            log.error("超时关单消息发送失败，等兜底扫描补 orderNo={} deliverAt={}", order.getOrderNo(), deliverAt, e);
        }
    }
}
