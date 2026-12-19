package com.locallife.coupon.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.shard.ShardRule;
import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MQ 批量消费的落库编排：一批消息按 (templateId, 物理片) 分组后调用批量 writer。
 * <p>
 * 分组是这条路线的关键：一条批量 INSERT 不能跨片，所以同一批里出现多个片必须拆成多个事务。
 * 与 Stream 版本的差别在于批次来源——Stream 的 key 天生带片号，MQ 的一批是任意消息，只能在这里分。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SeckillClaimBatchHandler {

    private final ObjectMapper objectMapper;
    private final SeckillBatchWriter writer;
    private final SeckillCompensationService compensationService;

    /**
     * 处理一批消息。
     *
     * @return true 表示整批处理成功；false 表示有分组落库失败，需要重投
     */
    boolean handle(List<String> payloads) {
        if (payloads == null || payloads.isEmpty()) {
            return true;
        }
        boolean allPersisted = true;
        for (Map.Entry<Long, Map<Integer, List<SeckillClaimMessage>>> byTemplate
                : groupByShard(payloads).entrySet()) {
            for (Map.Entry<Integer, List<SeckillClaimMessage>> byShard : byTemplate.getValue().entrySet()) {
                if (!persistGroup(byTemplate.getKey(), byShard.getKey(), byShard.getValue())) {
                    allPersisted = false;
                }
            }
        }
        return allPersisted;
    }

    /** 解析消息并按 templateId + 物理片分组；坏消息在这里被丢弃，不阻塞整批。 */
    private Map<Long, Map<Integer, List<SeckillClaimMessage>>> groupByShard(List<String> payloads) {
        Map<Long, Map<Integer, List<SeckillClaimMessage>>> grouped = new LinkedHashMap<>();
        for (String payload : payloads) {
            SeckillClaimMessage message = parse(payload);
            if (message == null) {
                continue;
            }
            int shard = ShardRule.physicalShard(ShardRule.logicalShard(message.userId()));
            grouped.computeIfAbsent(message.templateId(), key -> new LinkedHashMap<>())
                    .computeIfAbsent(shard, key -> new ArrayList<>())
                    .add(message);
        }
        return grouped;
    }

    private SeckillClaimMessage parse(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            SeckillClaimMessage message = objectMapper.readValue(payload, SeckillClaimMessage.class);
            if (message.claimId() == null || message.userId() == null || message.templateId() == null) {
                log.warn("[秒杀 MQ 批量] 消息缺必要字段，忽略 claimId={}", message.claimId());
                return null;
            }
            return message;
        } catch (Exception e) {
            log.warn("[秒杀 MQ 批量] 消息解析失败，忽略", e);
            return null;
        }
    }

    /** 一个 (templateId, 片) 分组走一个事务；失败只影响这一组，其他组继续。 */
    private boolean persistGroup(Long templateId, int shard, List<SeckillClaimMessage> messages) {
        try {
            List<CouponClaim> claims = writer.persist(new SeckillClaimBatch(templateId, shard, messages));
            if (claims.size() != messages.size()) {
                throw new IllegalStateException("批量 writer 返回数量不一致");
            }
            for (int i = 0; i < claims.size(); i++) {
                finishOne(claims.get(i), messages.get(i));
            }
            return true;
        } catch (RuntimeException e) {
            log.error("[秒杀 MQ 批量] 落库失败 templateId={} shard={} size={}",
                    templateId, shard, messages.size(), e);
            return false;
        }
    }

    private void finishOne(CouponClaim claim, SeckillClaimMessage message) {
        if (claim == null) {
            return;
        }
        // 同一 claim 的另一笔预扣需要在收尾删除 attempt 之前单独回补。
        if (message.attemptId() != null && !message.attemptId().equals(claim.getAttemptId())) {
            compensationService.compensateAttempt(new SeckillAttemptCompensation(
                    message.attemptId(), message.claimId(), message.userId(), message.templateId(),
                    "DUPLICATE", "increment"));
        }
        compensationService.finishClaim(claim, message.claimId(), message.attemptId());
    }
}
