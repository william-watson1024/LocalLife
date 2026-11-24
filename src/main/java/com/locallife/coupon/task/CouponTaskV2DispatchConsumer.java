package com.locallife.coupon.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** V2 分发消费者：批次消息和 end 消息共用，batchNo 为空即收尾。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${coupon.task.enabled:true} && '${coupon.task.engine:v2}' == 'v2'")
@RocketMQMessageListener(
        topic = "${coupon.task.dispatch-topic:coupon-task-dispatch}",
        consumerGroup = "${coupon.task.v2-dispatch-group:ll-coupon-task-dispatch}",
        selectorExpression = "*",
        consumeThreadNumber = 4)
public class CouponTaskV2DispatchConsumer implements RocketMQListener<String> {

    private final ObjectMapper objectMapper;
    private final CouponTaskV2DispatchService dispatchService;

    @Override
    public void onMessage(String payload) {
        if (payload == null || payload.isBlank()) return;
        CouponTaskDispatchMessage message;
        try {
            message = objectMapper.readValue(payload, CouponTaskDispatchMessage.class);
        } catch (Exception e) {
            log.warn("[定向发券V2] 分发消息格式错误 payload={}", payload, e);
            return;
        }
        if (message.taskId() == null) return;
        dispatchService.handle(message);
    }
}
