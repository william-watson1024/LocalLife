package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** V2 读取消费者：只负责读 Excel、预扣 Redis、发批次消息。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${coupon.task.enabled:true} && '${coupon.task.engine:v2}' == 'v2'")
@RocketMQMessageListener(
        topic = "${coupon.task.topic:coupon-task-execute}",
        consumerGroup = "${coupon.task.v2-reader-group:ll-coupon-task-reader}",
        selectorExpression = "${coupon.task.tag:execute}",
        consumeThreadNumber = 2)
public class CouponTaskV2ReaderConsumer implements RocketMQListener<String> {

    private final CouponTaskV2ReaderService readerService;

    @Override
    public void onMessage(String payload) {
        if (payload == null || payload.isBlank()) return;
        try {
            readerService.execute(Long.parseLong(payload.trim()));
        } catch (NumberFormatException e) {
            log.warn("[定向发券V2] 读取消息格式错误 payload={}", payload);
        }
    }
}
