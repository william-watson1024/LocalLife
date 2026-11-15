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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {

    /** 处理结果，给任务做计数用 */
    public enum Outcome { SKIPPED, SUCCESS, PROCESSING, FAILED }

    private final List<PaymentGateway> gateways;
    private final PaymentRefundMapper refundMapper;

    @Value("${payment.refund.max-retry:5}")
    private int maxRetry;

    /**
     * 发起退款。先抢占，抢不到说明别的实例/别的轮次已经在处理了。
     * <p>
     * 调用渠道抛异常时**不能**当成失败直接重试——请求可能已经到达渠道，
     * 只是响应没回来。这种情况必须停在「退款中」，交给查询路径确认。
     */
    public Outcome tryRefund(PaymentRefund refund) {
        if (refundMapper.claim(refund.getId(), maxRetry) == 0) {
            return Outcome.SKIPPED;
        }

        PaymentRefund current = refundMapper.selectById(refund.getId());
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
        PaymentRefund current = refundMapper.selectById(refund.getId());
        if (current == null || current.getStatus() == null
                || current.getStatus() != PaymentRefund.PROCESSING) {
            return Outcome.SKIPPED;
        }

        PaymentGateway gateway = gateway(current.getChannel());
        if (gateway == null) {
            return Outcome.SKIPPED;
        }

        try {
            return apply(current, gateway.queryRefund(current));
        } catch (RuntimeException e) {
            log.warn("[退款] 查询失败，下一轮再试 refundId={}", current.getId(), e);
            return Outcome.PROCESSING;
        }
    }

    private Outcome apply(PaymentRefund refund, RefundResult result) {
        return switch (result.status()) {
            case SUCCESS -> {
                int rows = refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                        .eq(PaymentRefund::getId, refund.getId())
                        .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                        .set(PaymentRefund::getStatus, PaymentRefund.DONE)
                        .set(PaymentRefund::getRefundedAt, LocalDateTime.now())
                        .set(PaymentRefund::getLastError, null));
                if (rows > 0) {
                    log.info("[退款] 成功 refundId={} orderNo={} amount={}",
                            refund.getId(), refund.getOrderNo(), refund.getAmount());
                }
                yield Outcome.SUCCESS;
            }
            case FAILED -> {
                markFailed(refund, result.message());
                yield Outcome.FAILED;
            }
            case PROCESSING -> {
                log.info("[退款] 处理中，等下一轮查询 refundId={} msg={}", refund.getId(), result.message());
                yield Outcome.PROCESSING;
            }
        };
    }

    private void markFailed(PaymentRefund refund, String error) {
        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getId, refund.getId())
                .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                .set(PaymentRefund::getStatus, PaymentRefund.FAILED)
                .set(PaymentRefund::getLastError, truncate(error)));
        log.warn("[退款] 失败 refundId={} orderNo={} err={}", refund.getId(), refund.getOrderNo(), error);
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
