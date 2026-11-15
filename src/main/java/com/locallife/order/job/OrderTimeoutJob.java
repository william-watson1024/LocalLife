package com.locallife.order.job;

import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 兜底扫描：消息发不出去、消费反复失败、broker 挂了——最后一道网。
 * <p>
 * 正常情况下它一条也捞不到，所以频率可以放得很低（5 分钟）。
 * 宽限期是刻意的：MQ 在截止后几秒就会关掉，扫描只该处理「漏网之鱼」，
 * 不该和主路径抢同一批订单。
 * <p>
 * 关单动作复用了消费端的同一条幂等路径（{@link OrderService#closeExpired}），
 * 所以两条触发路径同时打到同一张单也不会重复回补库存。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "order.close-scan.enabled", havingValue = "true", matchIfMissing = true)
public class OrderTimeoutJob {

    private final OrderService orderService;

    @Value("${order.close-scan.grace-seconds:300}")
    private long graceSeconds;

    @Value("${order.close-scan.batch-size:200}")
    private int batchSize;

    @Value("${order.close-scan.max-rounds:10}")
    private int maxRounds;

    @Scheduled(fixedDelayString = "${order.close-scan.interval-ms:300000}",
            initialDelayString = "${order.close-scan.initial-delay-ms:30000}")
    public void scheduled() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("[关单兜底] 本轮执行异常", e);
        }
    }

    /**
     * 跑一轮，返回真正关掉的条数。
     * 抽成 public 是为了测试和手工触发能直接调，不用等调度器。
     */
    public int runOnce() {
        int closed = 0;
        int skipped = 0;
        int failed = 0;

        for (int round = 0; round < maxRounds; round++) {
            LocalDateTime before = LocalDateTime.now().minusSeconds(graceSeconds);
            List<Order> batch = orderService.findExpiredBefore(before, batchSize);
            if (batch.isEmpty()) {
                break;
            }

            int closedInBatch = 0;
            for (Order order : batch) {
                try {
                    if (orderService.closeExpired(order)) {
                        closed++;
                        closedInBatch++;
                    } else {
                        skipped++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("[关单兜底] 关闭失败 orderNo={}", order.getOrderNo(), e);
                }
            }

            // 一整批都被别的线程抢先处理了，再查下去还是同一批，没必要空转
            if (closedInBatch == 0) {
                break;
            }
            if (batch.size() < batchSize) {
                break;
            }
        }

        if (closed > 0 || failed > 0) {
            log.info("[关单兜底] 关闭={} 跳过={} 失败={}", closed, skipped, failed);
        }
        return closed;
    }
}
