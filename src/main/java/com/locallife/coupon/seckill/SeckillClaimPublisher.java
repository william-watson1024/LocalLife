package com.locallife.coupon.seckill;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.shard.ShardRule;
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

/**
 * 秒杀领取消息生产者。
 * <p>
 * 用 syncSend 等 broker 落盘，再让接口返回 QUEUED：这里等的是 MQ ack，不是 MySQL。
 * 发送失败必须让调用方补偿 Redis；消息真的进了 broker 但客户端超时的极端情况，
 * 由 consumer 的 claimId 幂等和 DB 兜底处理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SeckillClaimPublisher {

    private final RocketMQTemplate rocketMQTemplate;
    private final ObjectMapper objectMapper;

    @Value("${coupon.seckill.topic:coupon-seckill}")
    private String topic;
    @Value("${coupon.seckill.tag:claim}")
    private String tag;
    @Value("${coupon.seckill.send-timeout-ms:1000}")
    private long sendTimeoutMs;
    @Value("${rocketmq.publish-enabled:true}")
    private boolean publishEnabled;
    /** 开启后按 user_id 算出的物理片做顺序发送：同一片的消息固定落在同一个队列。 */
    @Value("${coupon.seckill.orderly-send:false}")
    private boolean orderlySend;

    public void send(SeckillClaimMessage message) {
        if (!publishEnabled) {
            throw new IllegalStateException("rocketmq.publish-enabled=false");
        }
        Message<String> mq = buildMessage(message, serialize(message));
        sendAndVerify(mq, message);
    }

    private String serialize(SeckillClaimMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("秒杀消息序列化失败", e);
        }
    }

    private static Message<String> buildMessage(SeckillClaimMessage message, String payload) {
        return MessageBuilder.withPayload(payload)
                .setHeader(RocketMQHeaders.KEYS, message.claimId())
                .build();
    }

    private void sendAndVerify(Message<String> mq, SeckillClaimMessage message) {
        try {
            SendResult result = send(mq, message);
            // syncSend 返回只代表 broker ack；非 SEND_OK 不能当成已受理。
            // 本地 broker 是 ASYNC_FLUSH，SEND_OK 也不等于落盘；真正的发券终态仍由 DB 唯一键裁决。
            requireSendOk(result);
        } catch (RuntimeException e) {
            log.warn("[秒杀] 消息发送失败 claimId={}", message.claimId(), e);
            throw new IllegalStateException("秒杀消息发送失败", e);
        }
    }

    private SendResult send(Message<String> mq, SeckillClaimMessage message) {
        if (!orderlySend) {
            return rocketMQTemplate.syncSend(topic + ":" + tag, mq, sendTimeoutMs);
        }
        return rocketMQTemplate.syncSendOrderly(topic + ":" + tag, mq, shardKey(message), sendTimeoutMs);
    }

    /** 顺序发送的 hashKey：同一物理片映射到同一个队列，消费端一批才有机会同片。 */
    private static String shardKey(SeckillClaimMessage message) {
        return String.valueOf(ShardRule.physicalShard(ShardRule.logicalShard(message.userId())));
    }

    private static void requireSendOk(SendResult result) {
        if (result != null && result.getSendStatus() == SendStatus.SEND_OK) {
            return;
        }
        String status = result == null ? "null" : String.valueOf(result.getSendStatus());
        throw new IllegalStateException("秒杀消息发送状态非 SEND_OK: " + status);
    }
}
