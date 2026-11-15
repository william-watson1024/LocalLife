package com.locallife.payment.job;

import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import com.locallife.payment.service.RefundService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款任务：把 payment_refund 这个「只进不出的箱子」搬空。
 * <p>
 * 两条路径，不能混：
 * <ul>
 *   <li><b>发起</b>：status = 0 或 2，抢占后调渠道退款；</li>
 *   <li><b>查询</b>：status = 3，只查不发——钱可能已经退出去了，再发一次就是退两次。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "payment.refund.enabled", havingValue = "true", matchIfMissing = true)
public class RefundJob {

    private final RefundService refundService;
    private final PaymentRefundMapper refundMapper;

    @Value("${payment.refund.batch-size:50}")
    private int batchSize;

    @Value("${payment.refund.max-rounds:5}")
    private int maxRounds;

    @Value("${payment.refund.min-age-seconds:30}")
    private long minAgeSeconds;

    @Value("${payment.refund.query-age-seconds:60}")
    private long queryAgeSeconds;

    @Value("${payment.refund.max-retry:5}")
    private int maxRetry;

    @Scheduled(fixedDelayString = "${payment.refund.interval-ms:60000}",
            initialDelayString = "${payment.refund.initial-delay-ms:20000}")
    public void scheduled() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("[退款任务] 本轮异常", e);
        }
    }

    /** 跑一轮，返回真正退成功的条数。抽成 public 是为了测试和手工触发能直接调。 */
    public int runOnce() {
        int done = 0;
        int failed = 0;
        int processing = 0;
        int skipped = 0;

        // ① 发起：待退款 / 失败重试
        for (int round = 0; round < maxRounds; round++) {
            List<PaymentRefund> batch = refundMapper.findToRefund(
                    LocalDateTime.now().minusSeconds(minAgeSeconds), maxRetry, batchSize);
            if (batch.isEmpty()) {
                break;
            }

            int acted = 0;
            for (PaymentRefund refund : batch) {
                try {
                    switch (refundService.tryRefund(refund)) {
                        case SUCCESS -> { done++; acted++; }
                        case PROCESSING -> { processing++; acted++; }
                        case FAILED -> { failed++; acted++; }
                        case SKIPPED -> skipped++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("[退款任务] 处理异常 refundId={}", refund.getId(), e);
                }
            }

            // 一整批都没动就说明全被别的实例抢走了，再查还是同一批
            if (acted == 0 || batch.size() < batchSize) {
                break;
            }
        }

        // ② 查询：退款中，等渠道那边有结果
        List<PaymentRefund> pending = refundMapper.findToQuery(
                LocalDateTime.now().minusSeconds(queryAgeSeconds), batchSize);
        for (PaymentRefund refund : pending) {
            try {
                switch (refundService.queryPending(refund)) {
                    case SUCCESS -> done++;
                    case FAILED -> failed++;
                    case PROCESSING -> processing++;
                    case SKIPPED -> skipped++;
                }
            } catch (RuntimeException e) {
                log.warn("[退款任务] 查询异常 refundId={}", refund.getId(), e);
            }
        }

        if (done + failed + processing > 0) {
            log.info("[退款任务] 成功={} 失败={} 处理中={} 跳过={}", done, failed, processing, skipped);
        }
        return done;
    }
}
