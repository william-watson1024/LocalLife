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
        Tally tally = new Tally();

        // ① 发起：待退款 / 失败重试
        refundPendingBatches(tally);

        // ② 查询：退款中，且到了 next_check_at（退避时间由 RefundService 维护）
        queryInFlightRefunds(tally);

        tally.logIfActive();
        return tally.done;
    }

    /** 按批抢占待退款/失败重试的记录；一整批都没动就说明被别的实例抢光了，本轮到此为止。 */
    private void refundPendingBatches(Tally tally) {
        for (int round = 0; round < maxRounds; round++) {
            List<PaymentRefund> batch = refundMapper.findToRefund(
                    LocalDateTime.now().minusSeconds(minAgeSeconds), maxRetry, batchSize);
            if (batch.isEmpty()) {
                return;
            }

            int acted = refundBatch(batch, tally);
            if (acted == 0 || batch.size() < batchSize) {
                return;
            }
        }
    }

    /** 逐条发起退款，返回本批真正推进过状态（成功/处理中/失败）的条数。 */
    private int refundBatch(List<PaymentRefund> batch, Tally tally) {
        int acted = 0;
        for (PaymentRefund refund : batch) {
            try {
                switch (refundService.tryRefund(refund)) {
                    case SUCCESS -> { tally.done++; acted++; }
                    case PROCESSING -> { tally.processing++; acted++; }
                    case FAILED -> { tally.failed++; acted++; }
                    case SKIPPED -> tally.skipped++;
                }
            } catch (RuntimeException e) {
                tally.failed++;
                log.warn("[退款任务] 处理异常 refundId={}", refund.getId(), e);
            }
        }
        return acted;
    }

    /** 查询退款中的记录：只查不发，钱可能已经退出去了，再发一次就是退两次。 */
    private void queryInFlightRefunds(Tally tally) {
        List<PaymentRefund> pending = refundMapper.findToQuery(LocalDateTime.now(), batchSize);
        for (PaymentRefund refund : pending) {
            try {
                switch (refundService.queryPending(refund)) {
                    case SUCCESS -> tally.done++;
                    case FAILED -> tally.failed++;
                    case PROCESSING -> tally.processing++;
                    case SKIPPED -> tally.skipped++;
                }
            } catch (RuntimeException e) {
                log.warn("[退款任务] 查询异常 refundId={}", refund.getId(), e);
            }
        }
    }

    /** 一轮的计数，最后统一打一条摘要，避免逐条刷日志。 */
    private static final class Tally {
        private int done;
        private int failed;
        private int processing;
        private int skipped;

        private void logIfActive() {
            if (done + failed + processing > 0) {
                log.info("[退款任务] 成功={} 失败={} 处理中={} 跳过={}", done, failed, processing, skipped);
            }
        }
    }
}
