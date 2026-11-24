package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.time.ZoneId;

/** 定向发券 MQ 生产者；任务先落库，消息只是触发器。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponTaskPublisher {

    private final RocketMQTemplate rocketMQTemplate;
    private final CouponTaskProperties properties;

    @Value("${rocketmq.publish-enabled:true}")
    private boolean publishEnabled;

    public void publishExecute(CouponTask task) {
        if (!publishEnabled) {
            log.warn("[定向发券] publish-enabled=false，任务留在 PENDING taskId={}", task.getId());
            return;
        }
        String payload = String.valueOf(task.getId());
        Message<String> message = MessageBuilder.withPayload(payload)
                .setHeader(RocketMQHeaders.KEYS, "coupon-task-" + task.getId())
                .build();
        try {
            if (task.getScheduledAt() != null && task.getScheduledAt().isAfter(java.time.LocalDateTime.now())) {
                long deliverAt = task.getScheduledAt()
                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                rocketMQTemplate.syncSendDeliverTimeMills(
                        properties.getTopic() + ":" + properties.getTag(), message, deliverAt);
            } else {
                send(properties.getTopic() + ":" + properties.getTag(), message);
            }
        } catch (RuntimeException e) {
            // 任务已经是 PENDING，恢复任务会再投；这里不把创建请求打失败
            log.error("[定向发券] 投递执行消息失败 taskId={}", task.getId(), e);
        }
    }

    public void publishExecuteById(Long taskId) {
        if (!publishEnabled) {
            log.warn("[定向发券] publish-enabled=false，跳过重投 taskId={}", taskId);
            return;
        }
        Message<String> message = MessageBuilder.withPayload(String.valueOf(taskId))
                .setHeader(RocketMQHeaders.KEYS, "coupon-task-" + taskId)
                .build();
        send(properties.getTopic() + ":" + properties.getTag(), message);
    }

    private void send(String destination, Message<String> message) {
        SendResult result = rocketMQTemplate.syncSend(destination, message, properties.getSendTimeoutMs());
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("MQ 发送状态非 SEND_OK: "
                    + (result == null ? "null" : result.getSendStatus()));
        }
    }
}
