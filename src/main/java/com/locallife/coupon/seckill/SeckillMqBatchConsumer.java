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
 * 直接消费 RocketMQ 的批量版本：一批 {@link MessageExt} 交给 {@link SeckillClaimBatchHandler} 落库。
 * <p>
 * 与 {@link SeckillClaimListener} 互斥，用 {@code coupon.seckill.consumer-mode} 切换。
 * 这条路省掉了 Redis Stream 那一跳，代价是批的边界由 broker 决定（同一 queue 里凑够 N 条），
 * 不再保证"同一片"，所以落库前必须重新分组。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.consumer-mode", havingValue = "mq-batch")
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
