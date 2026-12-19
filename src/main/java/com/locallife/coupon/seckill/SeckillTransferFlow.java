package com.locallife.coupon.seckill;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.enabled", havingValue = "true", matchIfMissing = true)
class SeckillTransferFlow {
    private final SeckillTransferLedger ledger;
    private final SeckillTransferStock stock;
    private final RocketMQTemplate mq;
    @Value("${coupon.seckill.topic:coupon-seckill}")
    private String topic;

    void start(SeckillTransfer t, String epoch) {
        ledger.prepare(t);
        // 不确定的提交结果交给扫描任务根据持久状态推进，不能在 catch 中解冻。
        if (!stock.freeze(t, epoch) || !ledger.debit(t)) {
            cancel(t);
            return;
        }
        publish(t);
    }

    private void publish(SeckillTransfer t) {
        var sent = mq.syncSend(topic + ":transfer", t.source() + ":" + t.transferId(), 1000L);
        if (sent == null || sent.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("调拨消息未确认，等待重新投递");
        }
    }

    void receive(String payload) {
        if (payload.length() < 3 || payload.charAt(1) != ':' ||
                (payload.charAt(0) != '0' && payload.charAt(0) != '1')) {
            log.warn("忽略无效调拨通知");
            return;
        }
        // MQ 只传标识，金额和目标库以转出流水为准。
        var t = ledger.find(payload.substring(2), payload.charAt(0) - '0');
        if (t == null) return;
        if ("DEBITED".equals(t.status())) {
            ledger.credit(t);
            ledger.credited(t);
            complete(t, true);
        } else if ("CREDITED".equals(t.status())) {
            complete(t, true);
        }
    }

    void recover(SeckillTransfer t) {
        switch (t.status()) {
            case "PREPARED" -> cancel(t);
            case "DEBITED" -> publish(t);
            case "CREDITED" -> complete(t, true);
            case "CANCELLED" -> complete(t, false);
            default -> throw new IllegalArgumentException("未知调拨状态");
        }
    }

    private void cancel(SeckillTransfer t) {
        if (ledger.cancel(t)) complete(t, false);
    }

    private void complete(SeckillTransfer t, boolean confirmed) {
        stock.settle(t, confirmed);
        ledger.finish(t);
    }

    @Scheduled(fixedDelayString = "${coupon.seckill.transfer.recovery-ms:10000}", initialDelay = 15000)
    void retry() {
        for (int source = 0; source <= 1; source++) {
            try {
                for (var t : ledger.pending(source, 20)) {
                    try {
                        recover(t);
                    } catch (RuntimeException e) {
                        log.error("调拨恢复失败 id={}", t.transferId(), e);
                    }
                }
            } catch (RuntimeException e) {
                log.error("调拨扫描失败 source={}", source, e);
            }
        }
    }
}
