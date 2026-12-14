package com.locallife.coupon.seckill;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerOrderly;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 秒杀落库消费者：一次取一批 {@link MessageExt} 交给 {@link SeckillClaimBatchHandler}。
 * <p>
 * 必须用顺序监听器 + 显式 pullBatchSize，否则客户端每次只投 1 条、批大小静默退化。
 * 落库成功才返回 SUCCESS，也就是 ACK 在 DB 提交之后，进程崩溃会重投。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.enabled", havingValue = "true", matchIfMissing = true)
class SeckillMqBatchConsumer {

    private final SeckillClaimBatchHandler handler;

    @Value("${rocketmq.name-server:127.0.0.1:9876}")
    private String nameServer;
    @Value("${coupon.seckill.topic:coupon-seckill}")
    private String topic;
    @Value("${coupon.seckill.tag:claim}")
    private String tag;
    @Value("${coupon.seckill.consumer-group:ll-coupon-seckill-consumer}")
    private String consumerGroup;
    @Value("${coupon.seckill.mq-batch.batch-size:32}")
    private int batchSize;
    @Value("${coupon.seckill.mq-batch.threads:8}")
    private int threads;

    private DefaultMQPushConsumer consumer;

    @PostConstruct
    void start() {
        DefaultMQPushConsumer pushConsumer = new DefaultMQPushConsumer(consumerGroup);
        pushConsumer.setNamesrvAddr(nameServer);
        pushConsumer.setConsumeMessageBatchMaxSize(batchSize);
        pushConsumer.setPullBatchSize(batchSize);
        pushConsumer.setConsumeThreadMin(threads);
        pushConsumer.setConsumeThreadMax(threads);
        pushConsumer.registerMessageListener(
                (MessageListenerOrderly) (messages, context) -> consume(messages));
        try {
            pushConsumer.subscribe(topic, tag);
            pushConsumer.start();
        } catch (MQClientException e) {
            throw new IllegalStateException("秒杀 MQ 批量消费者启动失败", e);
        }
        this.consumer = pushConsumer;
        // 启动自检：这四项任何一项不对，批大小会静默退化到 1，吞吐掉回 45 TPS 一档
        log.info("[秒杀 MQ 批量] 已启动 group={} topic={} tag={} listener=ORDERLY "
                        + "batchSize={} pullBatchSize={} threads={}",
                consumerGroup, topic, tag, batchSize, batchSize, threads);
        log.info("[秒杀 MQ 批量] 前提检查：topic 需 64 个队列 + 发送端 orderly-send=true，否则批会变小");
    }

    private ConsumeOrderlyStatus consume(List<MessageExt> messages) {
        List<String> payloads = messages.stream()
                .map(message -> new String(message.getBody(), StandardCharsets.UTF_8))
                .toList();
        return handler.handle(payloads)
                ? ConsumeOrderlyStatus.SUCCESS
                : ConsumeOrderlyStatus.SUSPEND_CURRENT_QUEUE_A_MOMENT;
    }

    @PreDestroy
    void stop() {
        if (consumer != null) {
            consumer.shutdown();
        }
    }
}
