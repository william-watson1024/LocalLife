package com.locallife.coupon.seckill;

import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.enabled", havingValue = "true", matchIfMissing = true)
@RocketMQMessageListener(topic = "${coupon.seckill.topic:coupon-seckill}",
        selectorExpression = "transfer", consumeThreadNumber = 2,
        consumerGroup = "${coupon.seckill.transfer.group:ll-seckill-transfer}")
public class SeckillTransferConsumer implements RocketMQListener<String> {
    private final SeckillTransferFlow flow;

    @Override
    public void onMessage(String payload) {
        flow.receive(payload);
    }
}
