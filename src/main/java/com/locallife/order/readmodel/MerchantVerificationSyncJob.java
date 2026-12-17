package com.locallife.order.readmodel;

import com.locallife.order.entity.OrderVerification;
import com.locallife.order.mapper.OrderVerificationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** 每轮消费到期待办，另按启动和周期触发账本核对。两条路径独立重试。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "merchant.verify.sync.enabled", havingValue = "true", matchIfMissing = true)
public class MerchantVerificationSyncJob {

    /** 单轮扫描最多翻多少页，防止异常数据把任务拖死。 */
    private static final int MAX_ROUNDS = 50;

    private final MerchantVerificationWriter writer;
    private final MerchantVerificationMapper readModel;
    private final OrderVerificationMapper ledger;

    private long lastFullSweepAt;
    private record Cursor(LocalDateTime since, LocalDateTime time, long id) {}
    private Cursor cursor;
    private final AtomicBoolean sweeping = new AtomicBoolean(false);

    @Value("${merchant.verify.sync.full-sweep-ms:1800000}")
    private long fullSweepMs;
    @Value("${merchant.verify.sync.lookback-days:2}")
    private long lookbackDays;
    @Value("${merchant.verify.sync.batch-size:200}")
    private int batchSize;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        run(true);
    }

    @Scheduled(fixedDelayString = "${merchant.verify.sync.check-ms:30000}",
            initialDelayString = "${merchant.verify.sync.initial-delay-ms:60000}")
    public void tick() {
        run(false);
    }

    private void run(boolean startup) {
        if (!sweeping.compareAndSet(false, true)) return;
        try {
            try {
                for (String no : ledger.dueOrders(batchSize)) {
                    retry(no);
                }
            } catch (Exception e) {
                log.error("[核销读模型] 读取待办失败，下轮重试", e);
            }
            if (startup || cursor != null ||
                    (fullSweepMs > 0 && System.currentTimeMillis() - lastFullSweepAt >= fullSweepMs)) {
                sweep();
            }
        } catch (Exception e) {
            log.warn("[核销读模型] 对账失败，下轮从上一页继续", e);
        } finally {
            sweeping.set(false);
        }
    }

    private void retry(String no) {
        try {
            if (ledger.claim(no) != 1) return;
            OrderVerification row = ledger.snapshot(no);
            if (row == null) {
                log.error("[核销读模型] 待办缺少账本记录 orderNo={}", no);
                return;
            }
            writer.apply(row);
        } catch (Exception e) {
            log.warn("[核销读模型] 同步失败，待租约到期后重试 orderNo={}", no, e);
        }
    }

    private void sweep() {
        if (cursor == null) {
            LocalDateTime since = LocalDateTime.now().minusDays(lookbackDays).withNano(0);
            cursor = new Cursor(since, since, 0L);
        }
        int repaired = 0;
        for (int round = 0; round < MAX_ROUNDS; round++) {
            var page = ledger.selectSince(cursor.since(), cursor.time(), cursor.id(), batchSize);
            if (!page.isEmpty()) repaired += repair(page);
            if (page.size() < batchSize) {
                cursor = null;
                lastFullSweepAt = System.currentTimeMillis();
                break;
            }
            OrderVerification last = page.getLast();
            cursor = new Cursor(cursor.since(), last.getVerifiedAt(), last.getId());
        }
        log.info("[核销读模型] 本轮修复={} 还有后续页={}", repaired, cursor != null);
    }

    /** 只补"账本有、读模型没有"的；已经有的一律不碰。 */
    private int repair(List<OrderVerification> page) {
        List<String> orderNos = page.stream().map(OrderVerification::getOrderNo).toList();
        Set<String> existing = new HashSet<>(readModel.selectExistingOrderNos(orderNos));
        int repaired = 0;
        for (OrderVerification record : page) {
            if (existing.contains(record.getOrderNo())) {
                continue;
            }
            writer.apply(record);
            repaired++;
        }
        return repaired;
    }
}
