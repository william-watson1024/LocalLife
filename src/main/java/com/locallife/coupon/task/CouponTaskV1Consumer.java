package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** V1 单消费者：整份名单在一条消息里跑完。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${coupon.task.enabled:true} && '${coupon.task.engine:v2}' == 'v1'")
@RocketMQMessageListener(
        topic = "${coupon.task.topic:coupon-task-execute}",
        consumerGroup = "${coupon.task.v1-consumer-group:ll-coupon-task-v1}",
        selectorExpression = "${coupon.task.tag:execute}",
        consumeThreadNumber = 2)
public class CouponTaskV1Consumer implements RocketMQListener<String> {

    private final CouponTaskV1Service service;

    @Override
    public void onMessage(String payload) {
        if (payload == null || payload.isBlank()) return;
        try {
            service.execute(Long.parseLong(payload.trim()));
        } catch (NumberFormatException e) {
            log.warn("[定向发券V1] 消息格式错误 payload={}", payload);
        }
    }
}
