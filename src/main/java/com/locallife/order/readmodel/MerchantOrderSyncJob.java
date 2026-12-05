package com.locallife.order.readmodel;

import com.locallife.order.entity.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 商家订单读模型的补偿：把「核销账本有、merchant_order 没有或还停在已支付」的行补齐。
 * <p>
 * 只读 {@code merchant_verification}（按 merchant_id 组织的单表），不扫 {@code orders} 的 64 张分片。
 * 触发点：
 * <ul>
 *   <li>启动时扫一次：上一轮可能死在「核销事务提交后、写读模型前」；</li>
 *   <li>定时兜底：监听器写失败只记日志，下一轮这里补。</li>
 * </ul>
 * 已经处于 60/70/80 的行不再重复写；只补缺失和仍停在 20 的。写失败让整轮失败、下轮重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "merchant.order.sync.enabled", havingValue = "true", matchIfMissing = true)
public class MerchantOrderSyncJob {

    private static final Set<Integer> ALREADY_SYNCED =
            Set.of(Order.VERIFIED, Order.REFUNDING, Order.REFUNDED);

    private final MerchantOrderMapper mapper;
    private final MerchantOrderWriter writer;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Value("${merchant.order.sync.batch-size:200}")
    private int batchSize;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        backfill("启动");
    }

    @Scheduled(fixedDelayString = "${merchant.order.sync.check-ms:60000}",
            initialDelayString = "${merchant.order.sync.initial-delay-ms:90000}")
    public void tick() {
        backfill("定时");
    }

    void backfill(String reason) {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            List<MerchantOrder> recent = mapper.selectRecentVerified(batchSize);
            if (recent.isEmpty()) {
                log.info("[商家订单读模型] {} 没有核销记录可补偿", reason);
                return;
            }

            List<String> orderNos = recent.stream().map(MerchantOrder::getOrderNo).toList();
            Map<String, Integer> existing = new HashMap<>();
            for (MerchantOrder row : mapper.selectExistingStatuses(orderNos)) {
                existing.put(row.getOrderNo(), row.getOrderStatus());
            }

            int repaired = 0;
            for (MerchantOrder row : recent) {
                Integer status = existing.get(row.getOrderNo());
                if (status != null && ALREADY_SYNCED.contains(status)) {
                    continue;
                }
                writer.applyVerifiedSnapshot(row);
                repaired++;
            }
            log.info("[商家订单读模型] {} 完成 扫描={} 补齐={}", reason, recent.size(), repaired);
        } catch (Exception e) {
            // 不吞成功：下个周期会重试，直到读模型和核销账本对上
            log.warn("[商家订单读模型] {} 失败，下个周期重试", reason, e);
        } finally {
            running.set(false);
        }
    }
}
