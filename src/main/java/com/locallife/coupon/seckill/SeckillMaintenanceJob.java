package com.locallife.coupon.seckill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀兜底任务，两个独立动作：
 * <ul>
 *   <li><b>在途 claim 超时</b>：MQ 消息发出后长时间没落库（丢消息、consumer 一直失败），
 *       从 pending 里捞出来，DB 没有终态记录就回补 Redis 并置 FAILED/TIMEOUT；</li>
 *   <li><b>库存对账</b>：没有在途 claim 时，用 DB 的 {@code total - issued} 校正 Redis stock。
 *       有 pending 时跳过，避免把「Redis 已预扣、DB 还没落」误判成漏扣。</li>
 * </ul>
 * 两个动作都只改 Redis；DB 永远是权威，方向只会少发，不会超发。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillMaintenanceJob {

    private final CouponSeckillService seckillService;
    private final SeckillTerminalService terminalService;
    private final SeckillClaimWriter claimWriter;
    private final CouponTemplateMapper templateMapper;

    @Value("${coupon.seckill.pending-timeout-seconds:600}")
    private long pendingTimeoutSeconds;
    @Value("${coupon.seckill.pending-batch-size:100}")
    private int pendingBatchSize;
    @Value("${coupon.seckill.reconcile.batch-size:200}")
    private int reconcileBatchSize;

    @Scheduled(fixedDelayString = "${coupon.seckill.pending-scan-interval-ms:30000}",
            initialDelayString = "${coupon.seckill.pending-initial-delay-ms:20000}")
    public void scheduledPending() {
        try {
            int handled = compensateOverdue();
            if (handled > 0) {
                log.info("[秒杀看门狗] 处理超时 claim {} 条", handled);
            }
        } catch (RuntimeException e) {
            log.error("[秒杀看门狗] 本轮异常", e);
        }
    }

    @Scheduled(fixedDelayString = "${coupon.seckill.reconcile.interval-ms:30000}",
            initialDelayString = "${coupon.seckill.reconcile.initial-delay-ms:15000}")
    public void scheduledReconcile() {
        try {
            int fixed = reconcileStock();
            if (fixed > 0) {
                log.info("[秒杀对账] 修正 {} 张券的 Redis 库存", fixed);
            }
        } catch (RuntimeException e) {
            log.error("[秒杀对账] 本轮异常", e);
        }
    }

    /** 返回本轮处理的超时 claim 数。public 方便手工触发。 */
    public int compensateOverdue() {
        long cutoff = System.currentTimeMillis() - TimeUnit.SECONDS.toMillis(pendingTimeoutSeconds);
        Set<String> ids = seckillService.overduePending(cutoff, pendingBatchSize);
        if (ids == null || ids.isEmpty()) return 0;

        int handled = 0;
        for (String claimId : ids) {
            CouponClaim claim = claimWriter.findByClaimId(claimId);
            if (claim != null) {
                // consumer 已经落库，只是 Redis 没写完；按 DB 终态补齐
                seckillService.finishClaim(claim);
                handled++;
                continue;
            }

            SeckillClaimState state = seckillService.claimState(claimId);
            if (state == null || !CouponSeckillService.QUEUED.equals(state.status())) {
                seckillService.removePending(claimId);
                continue;
            }
            if (state.templateId() == null || state.userId() == null) {
                seckillService.removePending(claimId);
                continue;
            }

            // 关键：看门狗先抢 DB 终态，抢到 FAILED 才允许回补 Redis。
            // 如果 consumer 已经先写 SUCCESS，markFailed 返回 SUCCESS，finishClaim 会按成功收尾，
            // 不会把库存加回去；如果 consumer 还阻塞在行锁上，后面它的 SUCCESS 插入会撞唯一键回滚。
            int claimCount = state.claimCount() == null ? 1 : state.claimCount();
            CouponClaim failed = terminalService.markFailed(
                    claimId, state.userId(), state.templateId(), claimCount, "TIMEOUT");
            seckillService.finishClaim(failed);
            handled++;
            log.warn("[秒杀看门狗] claim 超时，按 DB 终态收尾 claimId={} templateId={} status={}",
                    claimId, state.templateId(), failed.getStatus());
        }
        return handled;
    }

    /** 返回本轮修正的模板数。public 方便手工触发。 */
    public int reconcileStock() {
        Long pending = seckillService.pendingCount();
        if (pending != null && pending > 0) {
            return 0;
        }

        List<CouponTemplate> templates = templateMapper.selectList(
                new LambdaQueryWrapper<CouponTemplate>()
                        .eq(CouponTemplate::getSaleMode, 2)
                        .eq(CouponTemplate::getStatus, 1)
                        .gt(CouponTemplate::getEndAt, LocalDateTime.now())
                        .orderByAsc(CouponTemplate::getId)
                        .last("LIMIT " + reconcileBatchSize));

        int fixed = 0;
        for (CouponTemplate tpl : templates) {
            int total = tpl.getTotalCount() == null ? 0 : tpl.getTotalCount();
            int issued = tpl.getIssuedCount() == null ? 0 : tpl.getIssuedCount();
            long expected = Math.max(0, total - issued);

            Long current = seckillService.currentStock(tpl.getId());
            if (current == null) {
                // Redis 重启/过期：按 DB 重新预热，不覆盖用户次数
                seckillService.prepare(tpl, false);
                fixed++;
                continue;
            }
            if (current != expected) {
                log.warn("[秒杀对账] stock 不一致 templateId={} redis={} db={}",
                        tpl.getId(), current, expected);
                seckillService.setStock(tpl.getId(), expected);
                fixed++;
            }
        }
        return fixed;
    }
}
