package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.gateway.RefundResult;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 单条退款的处理：抢占 → 调渠道 → 回写结果。
 * <p>
 * 这里**不加 @Transactional**：调渠道是外部调用，把它包在数据库事务里会长时间占用连接；
 * 更重要的是，抢占（claim）本身就是提交过的原子操作，进程中途挂掉时记录会停在
 * 「退款中」，正好由查询路径去兜底——这比一个大事务更安全。
 * <p>
 * 查询结果不确定时不能原地不动，必须把 {@code next_check_at} 往后推：
 * 否则这些记录会一直排在最前面，把后面的退款单饿死。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {

    /** 处理结果，给任务做计数用 */
    public enum Outcome { SKIPPED, SUCCESS, PROCESSING, FAILED }

    private final List<PaymentGateway> gateways;
    private final PaymentRefundMapper refundMapper;
    private final RefundSettlementService settlementService;

    @Value("${payment.refund.max-retry:5}")
    private int maxRetry;

    /** 发起之后，隔多久第一次去查结果 */
    @Value("${payment.refund.query-first-delay-seconds:60}")
    private int firstQueryDelaySeconds;

    /** 查询退避的基数：第 n 次查询后等 base × 2^(n-1) 秒 */
    @Value("${payment.refund.query-backoff-seconds:60}")
    private long backoffBaseSeconds;

    @Value("${payment.refund.query-backoff-max-seconds:1800}")
    private long backoffMaxSeconds;

    /** 查这么多次还没结果，就退出自动流程交给人工 */
    @Value("${payment.refund.max-query-times:10}")
    private int maxQueryTimes;

    /** 本地结算连续失败这么多次就转人工，避免一直占着查询队列 */
    @Value("${payment.refund.max-settlement-failures:10}")
    private int maxSettlementFailures;

    /**
     * 发起退款。先抢占，抢不到说明别的实例/别的轮次已经在处理了。
     * <p>
     * 调用渠道抛异常时**不能**当成失败直接重试——请求可能已经到达渠道，
     * 只是响应没回来。这种情况必须停在「退款中」，交给查询路径确认。
     */
    public Outcome tryRefund(PaymentRefund refund) {
        if (refundMapper.claim(refund.getId(), refund.getOrderNo(), maxRetry, firstQueryDelaySeconds) == 0) {
            return Outcome.SKIPPED;
        }

        PaymentRefund current = refundMapper.selectByOrderNoAndId(refund.getOrderNo(), refund.getId());
        if (current == null) {
            return Outcome.SKIPPED;
        }

        PaymentGateway gateway = gateway(current.getChannel());
        if (gateway == null) {
            markFailed(current, "支付渠道未配置：" + current.getChannel());
            return Outcome.FAILED;
        }

        RefundResult result;
        try {
            result = gateway.refund(current);
        } catch (RuntimeException e) {
            log.warn("[退款] 调用渠道异常，结果未知，转为查询 refundId={}", current.getId(), e);
            return Outcome.PROCESSING;
        }
        return apply(current, result);
    }

    /** 查询「退款中」记录的真实结果 */
    public Outcome queryPending(PaymentRefund refund) {
        PaymentRefund current = refundMapper.selectByOrderNoAndId(refund.getOrderNo(), refund.getId());
        if (current == null || current.getStatus() == null
                || current.getStatus() != PaymentRefund.PROCESSING) {
            return Outcome.SKIPPED;
        }

        PaymentGateway gateway = gateway(current.getChannel());
        if (gateway == null) {
            return Outcome.SKIPPED;
        }

        RefundResult result;
        try {
            result = gateway.queryRefund(current);
        } catch (RuntimeException e) {
            // 查不动也要退避，否则每轮都撞同一批
            log.warn("[退款] 查询异常，稍后再试 refundId={}", current.getId(), e);
            defer(current, current.getQueryCount() == null ? 0 : current.getQueryCount());
            return Outcome.PROCESSING;
        }
        return apply(current, result);
    }

    private Outcome apply(PaymentRefund refund, RefundResult result) {
        return switch (result.status()) {
            case SUCCESS -> {
                // 渠道已成功，本地结算失败时异常向上抛：事务回滚，退款单保留在 3，
                // 下一轮查询路径会再次确认渠道结果并重试结算。
                // 先把异常落到 last_error，方便后台看到「卡在 3」的具体原因。
                RefundSettlementService.Result settled;
                try {
                    settled = settlementService.settle(refund.getId(), refund.getOrderNo());
                } catch (RuntimeException e) {
                    handleSettlementFailure(refund, e);
                    throw e;
                }
                if (settled == RefundSettlementService.Result.ALREADY_DONE) {
                    log.info("[退款] 渠道成功但本地已结算，幂等返回 refundId={}", refund.getId());
                }
                log.info("[退款] 成功 refundId={} orderNo={} amount={}",
                        refund.getId(), refund.getOrderNo(), refund.getAmount());
                yield Outcome.SUCCESS;
            }
            case FAILED -> {
                markFailed(refund, result.message());
                yield Outcome.FAILED;
            }
            case PROCESSING -> {
                int next = (refund.getQueryCount() == null ? 0 : refund.getQueryCount()) + 1;
                if (next >= maxQueryTimes) {
                    markManual(refund, "已查询 " + next + " 次仍未确认，转人工核对");
                    yield Outcome.FAILED;
                }
                defer(refund, next);
                yield Outcome.PROCESSING;
            }
        };
    }

    /**
     * 结算失败：累计失败次数并退避；达到上限转人工。
     * <p>
     * 结算事务已经回滚，这里在事务外单独更新退款单。必须推进 {@code next_check_at}，
     * 否则这批「渠道成功但本地结算失败」的记录会一直排在查询队头，把后面的退款饿死。
     */
    private void handleSettlementFailure(PaymentRefund refund, RuntimeException error) {
        String message = error.getClass().getSimpleName()
                + (error.getMessage() == null ? "" : ": " + error.getMessage());

        PaymentRefund current = refundMapper.selectByOrderNoAndId(refund.getOrderNo(), refund.getId());
        if (current == null || current.getStatus() == null
                || current.getStatus() != PaymentRefund.PROCESSING) {
            log.info("[退款] 结算失败但退款单已不在退款中，跳过退避 refundId={} status={}",
                    refund.getId(), current == null ? null : current.getStatus());
            return;
        }

        int failures = (current.getSettleFailCount() == null ? 0 : current.getSettleFailCount()) + 1;
        String lastError = truncate("本地结算连续失败 " + failures + " 次: " + message);

        if (failures >= maxSettlementFailures) {
            int rows = refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                    .eq(PaymentRefund::getOrderNo, refund.getOrderNo())
                    .eq(PaymentRefund::getId, refund.getId())
                    .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                    .set(PaymentRefund::getStatus, PaymentRefund.MANUAL)
                    .set(PaymentRefund::getSettleFailCount, failures)
                    .set(PaymentRefund::getLastError, lastError)
                    .set(PaymentRefund::getNextCheckAt, null));
            log.error("[退款] 本地结算连续失败，转人工 refundId={} orderNo={} failures={} rows={} err={}",
                    refund.getId(), refund.getOrderNo(), failures, rows, message);
            return;
        }

        long delay = backoffSeconds(failures);
        int rows = refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, refund.getOrderNo())
                .eq(PaymentRefund::getId, refund.getId())
                .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                .set(PaymentRefund::getSettleFailCount, failures)
                .set(PaymentRefund::getNextCheckAt, LocalDateTime.now().plusSeconds(delay))
                .set(PaymentRefund::getLastError, lastError));
        log.warn("[退款] 本地结算失败，{} 秒后重试 refundId={} 第 {} 次 rows={} err={}",
                delay, refund.getId(), failures, rows, message);
    }

    /** 把下次查询时间往后推，让出队头，别的退款单才有机会被处理 */
    private void defer(PaymentRefund refund, int nextQueryCount) {
        long delay = backoffSeconds(nextQueryCount);

        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, refund.getOrderNo())
                .eq(PaymentRefund::getId, refund.getId())
                .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                .set(PaymentRefund::getQueryCount, nextQueryCount)
                .set(PaymentRefund::getNextCheckAt, LocalDateTime.now().plusSeconds(delay)));

        log.info("[退款] 仍未确认，{} 秒后再查 refundId={} 第 {} 次",
                delay, refund.getId(), nextQueryCount);
    }

    private long backoffSeconds(int queryCount) {
        int shift = Math.min(Math.max(queryCount - 1, 0), 10);
        return Math.min(backoffBaseSeconds << shift, backoffMaxSeconds);
    }

    private void markFailed(PaymentRefund refund, String error) {
        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, refund.getOrderNo())
                .eq(PaymentRefund::getId, refund.getId())
                .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                .set(PaymentRefund::getStatus, PaymentRefund.FAILED)
                .set(PaymentRefund::getLastError, truncate(error))
                .set(PaymentRefund::getNextCheckAt, null));
        log.warn("[退款] 失败 refundId={} orderNo={} err={}", refund.getId(), refund.getOrderNo(), error);
    }

    /** 渠道长期给不出结论：退出自动流程，别再无限轮询下去 */
    private void markManual(PaymentRefund refund, String reason) {
        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, refund.getOrderNo())
                .eq(PaymentRefund::getId, refund.getId())
                .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                .set(PaymentRefund::getStatus, PaymentRefund.MANUAL)
                .set(PaymentRefund::getLastError, truncate(reason))
                .set(PaymentRefund::getNextCheckAt, null));
        log.error("[退款] 需人工处理 refundId={} orderNo={} amount={} reason={}",
                refund.getId(), refund.getOrderNo(), refund.getAmount(), reason);
    }

    private String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= 255 ? text : text.substring(0, 255);
    }

    private PaymentGateway gateway(String channel) {
        return gateways.stream()
                .filter(g -> g.channel().equalsIgnoreCase(channel))
                .findFirst()
                .orElse(null);
    }
}
