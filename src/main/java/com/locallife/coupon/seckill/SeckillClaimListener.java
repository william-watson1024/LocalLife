package com.locallife.coupon.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/**
 * 秒杀领取消费者。
 * <p>
 * 业务失败（售罄/下架/超领）都在 service 里处理并 ACK；只有真正的临时异常
 * （DB/Redis 不可用）才抛出，让 RocketMQ 重试。重投是幂等的，
 * 因为 claimId 已经写进 coupon_claim。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${coupon.seckill.enabled:true} && '${coupon.seckill.consumer-mode:stream}' == 'stream'")
@RocketMQMessageListener(
        topic = "${coupon.seckill.topic:coupon-seckill}",
        consumerGroup = "${coupon.seckill.consumer-group:ll-coupon-seckill-consumer}",
        selectorExpression = "${coupon.seckill.tag:claim}",
        consumeThreadNumber = 4)
public class SeckillClaimListener implements RocketMQListener<String> {

    private final ObjectMapper objectMapper;
    private final SeckillClaimService claimService;
    private final SeckillClaimOutbox outbox;

    @Override
    public void onMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            log.warn("[秒杀] 收到空消息，忽略");
            return;
        }
        SeckillClaimMessage message;
        try {
            message = objectMapper.readValue(payload, SeckillClaimMessage.class);
        } catch (Exception e) {
            // 格式错误重试也没用，记日志后 ACK，避免毒消息堵住队列
            log.warn("[秒杀] 消息格式错误，忽略 payload={}", payload, e);
            return;
        }
        if (message.claimId() == null || message.userId() == null || message.templateId() == null) {
            log.warn("[秒杀] 消息缺少必要字段，忽略 claimId={}", message.claimId());
            return;
        }
        if (outbox.enabled()) {
            // 先写 Redis outbox，再返回 ACK；后台 worker 批量落库
            outbox.enqueue(message);
            return;
        }
        claimService.handle(message);
    }
}
