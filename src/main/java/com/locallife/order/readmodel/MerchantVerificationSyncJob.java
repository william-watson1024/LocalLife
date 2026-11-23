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
import java.util.concurrent.atomic.AtomicLong;

/**
 * 商家读模型的对账/补偿。
 * <p>
 * 读模型是在核销事务提交之后写的，没有任何事务保证。漏写只有两个来源，分别兜住：
 * <ul>
 *   <li><b>写失败</b>：监听器当场 catch 到，{@link #markDirty} 记一笔，下个 tick 扫；</li>
 *   <li><b>提交后进程被杀</b>：没有任何信号，靠 {@link ApplicationReadyEvent} 启动时全扫一次。</li>
 * </ul>
 * tick 只做内存比较，不碰库：{@code failureSeq != sweptSeq} 才扫。用两个单调计数器而不是
 * 布尔，是为了不丢"扫描进行中又发生一次失败"——扫描开始时记下 seen，扫完只把 sweptSeq
 * 推进到 seen，扫描期间新增的失败序号更大，下个 tick 仍会被看到。
 * <p>
 * 扫描读账本，而账本按订单分片、查不到 merchant_id 的分片键，所以一次扫描是 64 个路由单元。
 * 它只在启动、失败后、兜底周期发生，稳态是 0 次。
 * <p>
 * 反方向的差异（读模型有、账本没有）不自动删：那说明有 bug 或脏写，记日志让人看。
 */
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

    private final AtomicLong failureSeq = new AtomicLong();
    private final AtomicLong sweptSeq = new AtomicLong();
    private final AtomicLong lastFullSweepAt = new AtomicLong(0);
    private final AtomicBoolean sweeping = new AtomicBoolean(false);

    @Value("${merchant.verify.sync.full-sweep-ms:1800000}")
    private long fullSweepMs;
    @Value("${merchant.verify.sync.lookback-days:2}")
    private long lookbackDays;
    @Value("${merchant.verify.sync.batch-size:200}")
    private int batchSize;

    /** 写读模型失败时调用：只记信号，不做 IO。 */
    public void markDirty(String orderNo) {
        failureSeq.incrementAndGet();
    }

    /** 进程重启：上一轮可能死在"提交后、写读模型前"，没有信号，只能无条件补一次。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        sweep("启动");
    }

    @Scheduled(fixedDelayString = "${merchant.verify.sync.check-ms:30000}",
            initialDelayString = "${merchant.verify.sync.initial-delay-ms:60000}")
    public void tick() {
        boolean uncovered = failureSeq.get() != sweptSeq.get();
        boolean stale = fullSweepMs > 0 && System.currentTimeMillis() - lastFullSweepAt.get() >= fullSweepMs;
        if (uncovered) {
            sweep("失败补偿");
        } else if (stale) {
            sweep("定时兜底");
        }
    }

    void sweep(String reason) {
        if (!sweeping.compareAndSet(false, true)) {
            return;
        }
        try {
            long seen = failureSeq.get();
            LocalDateTime since = LocalDateTime.now().minusDays(lookbackDays).withNano(0);
            int scanned = 0;
            int repaired = 0;
            LocalDateTime cursorTime = since;
            long cursorId = 0L;
            for (int round = 0; round < MAX_ROUNDS; round++) {
                List<OrderVerification> page = ledger.selectSince(since, cursorTime, cursorId, batchSize);
                if (page == null || page.isEmpty()) {
                    break;
                }
                scanned += page.size();
                repaired += repair(page);
                OrderVerification last = page.get(page.size() - 1);
                cursorTime = last.getVerifiedAt();
                cursorId = last.getId() == null ? 0L : last.getId();
                if (page.size() < batchSize) {
                    break;
                }
            }
            sweptSeq.set(seen);
            lastFullSweepAt.set(System.currentTimeMillis());
            log.info("[核销读模型] {} 完成 扫描={} 修复={}", reason, scanned, repaired);
        } catch (Exception e) {
            // 不推进 sweptSeq / lastFullSweepAt：下个 tick 会重试，直到成功
            log.warn("[核销读模型] {} 失败，下个周期重试", reason, e);
        } finally {
            sweeping.set(false);
        }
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
