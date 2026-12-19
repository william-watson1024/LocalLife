package com.locallife.coupon.seckill;

import com.locallife.common.shard.ShardRule;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;

@Slf4j
@Component
@RequiredArgsConstructor
class SeckillBalancer {
    private final SeckillTransferStock stock;
    private final Optional<SeckillTransferFlow> flow;

    private record Demand(long template, int source) {}
    private final Set<Demand> scheduled = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("seckill-transfer-", 0).factory());

    void afterClaim(long template, long user, long remaining) {
        if (remaining >= 0 && remaining <= stock.lowWater) request(template, user);
    }

    void request(long template, long user) {
        if (flow.isEmpty()) return;
        int target = ShardRule.physicalShard(ShardRule.logicalShard(user)) / ShardRule.TABLES_PER_SCHEMA;
        var demand = new Demand(template, 1 - target);
        if (!scheduled.add(demand)) return;
        try {
            // 短暂聚合空桶请求。跨实例的并发由同一 Redis hash 的冻结条件裁决。
            executor.schedule(() -> transfer(demand), 15, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            scheduled.remove(demand);
            log.warn("调拨调度已停止 templateId={}", template);
        }
    }

    private void transfer(Demand demand) {
        try {
            var plan = stock.plan(demand.template(), demand.source());
            if (plan != null) flow.orElseThrow().start(plan.transfer(), plan.epoch());
        } catch (RuntimeException e) {
            log.error("库存调拨失败 templateId={} source={}", demand.template(), demand.source(), e);
        } finally {
            scheduled.remove(demand);
        }
    }

    @PreDestroy
    void close() {
        executor.shutdown();
    }
}
