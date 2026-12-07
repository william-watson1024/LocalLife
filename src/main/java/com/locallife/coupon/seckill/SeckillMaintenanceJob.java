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
 *       从对应活动的 pending 里捞出来，先抢 DB 终态，抢到 FAILED 才回补 Redis；</li>
 *   <li><b>库存对账</b>：某个活动没有在途 claim 时，用 DB 的 {@code total - issued} 校正它的 stock。
 *       pending 改成按活动存，一条残留只影响这张券，不会让所有活动都跳过对账。</li>
 * </ul>
 * 两个动作都只改 Redis；DB 永远是权威，方向只会少发，不会超发。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillMaintenanceJob {

    private final SeckillMetaStore metaStore;
    private final SeckillClaimStore claimStore;
    private final SeckillCompensationService compensationService;
    private final SeckillTerminalService terminalService;
    private final SeckillClaimWriter claimWriter;
    private final CouponTemplateMapper templateMapper;

    @Value("${coupon.seckill.pending-timeout-seconds:600}")
    private long pendingTimeoutSeconds;
    @Value("${coupon.seckill.pending-batch-size:100}")
    private int pendingBatchSize;
    @Value("${coupon.seckill.reconcile.batch-size:200}")
    private int reconcileBatchSize;

    /** 轮转游标：每轮从上一页末尾继续，避免历史活动把前 200 个位置永久占满。 */
    private long pendingCursor;
    private long reconcileCursor;

    @Scheduled(fixedDelayString = "${coupon.seckill.pending-scan-interval-ms:30000}",
            initialDelayString = "${coupon.seckill.pending-initial-delay-ms:20000}")
    public void scheduledPending() {
        try {
            int handled = 0;
            // 按页轮转所有秒杀券；包含已下架/已结束的，避免残留永远清不掉
            for (CouponTemplate tpl : nextPendingPage()) {
                handled += compensateOverdue(tpl.getId());
            }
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

    /** 返回某个活动本轮处理的超时 claim 数。public 方便手工触发。 */
    public int compensateOverdue(Long templateId) {
        long cutoff = System.currentTimeMillis() - TimeUnit.SECONDS.toMillis(pendingTimeoutSeconds);
        Set<String> pendingIds = claimStore.overduePending(templateId, cutoff, pendingBatchSize);
        if (pendingIds == null || pendingIds.isEmpty()) return 0;

        int handled = 0;
        for (String pendingId : pendingIds) {
            if (compensatePending(templateId, pendingId)) {
                handled++;
            }
        }
        return handled;
    }

    /** pending member 现在就是 attemptId；老数据没有 attempt 记录时退回 claimId 处理。 */
    private boolean compensatePending(Long templateId, String pendingId) {
        SeckillAttempt attempt = claimStore.claimAttempt(pendingId);
        if (attempt != null) {
            return compensateTrackedAttempt(pendingId, attempt);
        }
        return compensateUntrackedClaim(templateId, pendingId);
    }

    /** 有 attempt 记录：DB 已有终态就收尾，没有就按 attempt 写 FAILED/TIMEOUT 再回补。 */
    private boolean compensateTrackedAttempt(String pendingId, SeckillAttempt attempt) {
        CouponClaim db = claimWriter.findByClaimId(attempt.userId(), attempt.claimId());
        if (db != null) {
            // DB 已有终态：只有 DB 记录的那次 attempt 是有效预扣；
            // pending 里的另一次 attempt 是缓存缺失后的重复预扣，单独回补。
            if (!pendingId.equals(db.getAttemptId())) {
                compensateDuplicate(pendingId, attempt);
            }
            compensationService.finishClaim(db, attempt.claimId(), pendingId);
            return true;
        }

        // 没有 DB 行：按 attempt 记录写 FAILED/TIMEOUT，再回补这次预扣。
        // 即使 claim hash 已经被删（P1.3），attempt 里仍有活动/用户/次数。
        int claimCount = attempt.claimCount() == null ? 1 : attempt.claimCount();
        CouponClaim failed = terminalService.markFailed(new SeckillFailedClaim(
                attempt.claimId(), pendingId, attempt.userId(), attempt.templateId(),
                claimCount, "TIMEOUT"));
        if (failed.getAttemptId() != null && !pendingId.equals(failed.getAttemptId())) {
            compensateDuplicate(pendingId, attempt);
        }
        compensationService.finishClaim(failed, attempt.claimId(), pendingId);
        log.warn("[秒杀看门狗] attempt 超时，按 DB 终态收尾 claimId={} attemptId={} status={}",
                attempt.claimId(), pendingId, failed.getStatus());
        return true;
    }

    /** 兼容旧数据：pending member 是 claimId，没有 attempt 记录。 */
    private boolean compensateUntrackedClaim(Long templateId, String pendingId) {
        SeckillClaimState state = claimStore.readClaim(pendingId);
        CouponClaim claim = state == null || state.userId() == null
                ? null : claimWriter.findByClaimId(state.userId(), pendingId);
        if (claim != null) {
            // observedAttemptId 也传 pendingId，确保旧格式的 member 被清掉
            compensationService.finishClaim(claim, pendingId, pendingId);
            return true;
        }
        if (isOrphanPending(state)) {
            claimStore.removePending(templateId, pendingId);
            claimStore.discardClaim(pendingId);
            return false;
        }

        int claimCount = state.claimCount() == null ? 1 : state.claimCount();
        CouponClaim failed = terminalService.markFailed(new SeckillFailedClaim(
                pendingId, null, state.userId(), state.templateId(), claimCount, "TIMEOUT"));
        compensationService.finishClaim(failed, pendingId, pendingId);
        log.warn("[秒杀看门狗] claim 超时，按 DB 终态收尾 claimId={} templateId={} status={}",
                pendingId, state.templateId(), failed.getStatus());
        return true;
    }

    /** 没有可恢复的 QUEUED claim：pending/claim 都是脏数据，直接清掉。 */
    private static boolean isOrphanPending(SeckillClaimState state) {
        return state == null || !CouponSeckillService.QUEUED.equals(state.status())
                || state.templateId() == null || state.userId() == null;
    }

    private void compensateDuplicate(String pendingId, SeckillAttempt attempt) {
        compensationService.compensateAttempt(new SeckillAttemptCompensation(
                pendingId, attempt.claimId(), attempt.userId(), attempt.templateId(),
                "DUPLICATE", "increment"));
    }

    /** 返回本轮修正的模板数。public 方便手工触发。 */
    public int reconcileStock() {
        int fixed = 0;
        for (CouponTemplate candidate : nextReconcilePage()) {
            if (reconcileOne(candidate.getId())) {
                fixed++;
            }
        }
        return fixed;
    }

    /** 单个活动对账：没有 pending 才用 DB 的 total - issued 校正 Redis stock。 */
    private boolean reconcileOne(Long templateId) {
        // 先记住 Redis 版本，再读 DB。期间新预扣即使已发券并清空 pending，也会改变版本。
        SeckillMetaStore.StockSnapshot snapshot = metaStore.stockSnapshot(templateId);
        if (snapshot == null) return false; // 缓存缺失时由实际领取入口按需预热
        if (hasPendingClaim(templateId)) {
            return false;
        }

        CouponTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null || !Integer.valueOf(1).equals(tpl.getStatus())) return false;
        long expected = expectedStock(tpl);
        if (snapshot.stock() == expected) {
            return false;
        }
        if (!metaStore.reconcileStockAtomic(templateId, expected, snapshot)) {
            return false;
        }
        log.warn("[秒杀对账] stock 不一致 templateId={} redis={} db={}",
                templateId, snapshot.stock(), expected);
        return true;
    }

    private boolean hasPendingClaim(Long templateId) {
        Long pending = claimStore.pendingCount(templateId);
        return pending != null && pending > 0;
    }

    private static long expectedStock(CouponTemplate tpl) {
        int total = tpl.getTotalCount() == null ? 0 : tpl.getTotalCount();
        int issued = tpl.getIssuedCount() == null ? 0 : tpl.getIssuedCount();
        return Math.max(0, total - issued);
    }

    private List<CouponTemplate> nextPendingPage() {
        List<CouponTemplate> page = templateMapper.selectList(
                new LambdaQueryWrapper<CouponTemplate>()
                        .select(CouponTemplate::getId)
                        .eq(CouponTemplate::getSaleMode, 2)
                        .gt(CouponTemplate::getId, pendingCursor)
                        .orderByAsc(CouponTemplate::getId)
                        .last("LIMIT " + reconcileBatchSize));
        pendingCursor = page.size() < reconcileBatchSize
                ? 0 : page.get(page.size() - 1).getId();
        return page;
    }

    private List<CouponTemplate> nextReconcilePage() {
        List<CouponTemplate> page = templateMapper.selectList(
                new LambdaQueryWrapper<CouponTemplate>()
                        .select(CouponTemplate::getId)
                        .eq(CouponTemplate::getSaleMode, 2)
                        .eq(CouponTemplate::getStatus, 1)
                        .gt(CouponTemplate::getEndAt, LocalDateTime.now())
                        .gt(CouponTemplate::getId, reconcileCursor)
                        .orderByAsc(CouponTemplate::getId)
                        .last("LIMIT " + reconcileBatchSize));
        reconcileCursor = page.size() < reconcileBatchSize
                ? 0 : page.get(page.size() - 1).getId();
        return page;
    }
}
