package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import com.locallife.merchant.notification.MerchantNotificationService;
import com.locallife.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V2 分发阶段：取一批用户，批量扣 DB 库存、按分片批量插 user_coupon、
 * 失败写失败表、回补库存，最后做收尾屏障。
 * <p>
 * 受众查询在 {@link CouponTaskV2AudienceService}，写券在 {@link CouponTaskV2CouponIssuer}；
 * 这里只保留批次编排、库存结算和任务收尾。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskV2DispatchService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;
    private final CouponTaskBatchService batchService;
    private final CouponTaskBatchSettlementService settlementService;
    private final CouponTaskV2AudienceService audienceService;
    private final CouponTaskV2CouponIssuer couponIssuer;
    private final MerchantNotificationService notificationService;

    public void handle(CouponTaskDispatchMessage message) {
        if (message.end()) {
            finalizeTask(message.taskId());
            return;
        }
        handleBatch(message);
    }

    private void handleBatch(CouponTaskDispatchMessage message) {
        BatchRun run = prepareBatch(message);
        if (run == null) {
            return;
        }
        if (!dispatchBatch(run)) {
            return;
        }
        finalizeTask(run.task.getId());
    }

    /**
     * 批次前置校验：任务、台账、模板、任务状态、暂存成员。
     * 任何一项不满足都先按“这批不再发”结算，再交给收尾屏障；返回 null 表示本消息处理完。
     */
    private BatchRun prepareBatch(CouponTaskDispatchMessage message) {
        long t0 = System.nanoTime();
        CouponTask task = taskMapper.selectById(message.taskId());
        if (task == null) return null;
        CouponTaskBatch batch = batchMapper.selectByTaskBatch(task.getId(), message.batchNo());
        if (batch == null) {
            log.warn("[定向发券V2] 批次台账不存在 taskId={} batch={}", task.getId(), message.batchNo());
            return null;
        }
        if (isSettled(batch)) {
            return null;
        }

        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (tpl == null || !isRunning(task)) {
            settleAbandoned(task, batch, tpl);
            finalizeTask(task.getId());
            return null;
        }
        long tSetup = System.nanoTime();

        List<CouponTaskStageUser> staged = parse(progress.batchMembers(task.getId(), batch.getBatchNo()));
        if (staged.isEmpty()) {
            // 暂存丢失：不能按“空批次成功”处理，否则这批用户会被跳过。
            settleAbandoned(task, batch, tpl);
            finalizeTask(task.getId());
            return null;
        }
        long tMembers = System.nanoTime();
        BatchRun run = new BatchRun(task, batch, tpl, staged);
        run.t0 = t0;
        run.tSetup = tSetup;
        run.tMembers = tMembers;
        return run;
    }

    /** @return false 表示台账已被看门狗结算，本消息到此为止（原实现也不做收尾） */
    private boolean dispatchBatch(BatchRun run) {
        loadAudience(run);
        selectEligible(run);
        reserveQuota(run);
        if (run.abandoned) {
            return false;
        }
        run.inserted = couponIssuer.insert(run.task, run.tpl, run.batch.getBatchNo(), run.toIssue);
        run.tInsert = System.nanoTime();
        settleBatch(run);
        return true;
    }

    /** 受众数据一次取齐：已发、用户快照、已领数、限领；时间点用于 profile 日志。 */
    private void loadAudience(BatchRun run) {
        run.userIds = run.staged.stream().map(CouponTaskStageUser::userId).distinct().toList();
        run.existing = audienceService.loadExisting(run.task, run.batch, run.userIds);
        run.tExisting = System.nanoTime();
        run.initialExisting = run.batch.getExistingCount() == null ? 0 : run.batch.getExistingCount();
        run.users = audienceService.loadUsers(run.userIds);
        run.tUsers = System.nanoTime();
        run.owned = audienceService.loadOwned(run.task, run.tpl, run.userIds);
        run.tCounts = System.nanoTime();
        run.limit = CouponTaskV2AudienceService.limitOf(run.tpl);
    }

    /** 逐人判定：父任务已发过的核销父失败记录；用户不存在/不可用/超限领写失败表；其余进入待发。 */
    private void selectEligible(BatchRun run) {
        for (CouponTaskStageUser user : run.staged) {
            if (run.existing.contains(user.userId())) {
                // 重试/续传时发现父任务其实已经发过：把父失败记录标记为已解决
                if (run.task.getParentTaskId() != null) {
                    failMapper.resolve(run.task.getParentTaskId(), user.userId(), run.task.getId());
                }
                continue;
            }
            User u = run.users.get(user.userId());
            if (u == null) {
                run.fails.add(fail(run, user, CouponTaskFail.USER_NOT_FOUND, "用户不存在"));
                continue;
            }
            if (u.getStatus() == null || u.getStatus() != 0) {
                run.fails.add(fail(run, user, CouponTaskFail.USER_DISABLED, "账号不可用"));
                continue;
            }
            if (run.owned.getOrDefault(user.userId(), 0) >= run.limit) {
                run.fails.add(fail(run, user, CouponTaskFail.LIMIT_REACHED, "已达领取上限"));
                continue;
            }
            run.eligible.add(user);
        }
    }

    /** 库存预扣：扣多少发多少，剩下的记“已发完”；台账已被看门狗结算时不能再插券。 */
    private void reserveQuota(BatchRun run) {
        run.reserved = batchService.reserve(run.batch, run.tpl.getId(), run.eligible.size());
        run.tReserve = System.nanoTime();
        CouponTaskBatch latest = batchMapper.selectById(run.batch.getId());
        if (latest != null && latest.getStatus() != null
                && latest.getStatus() == CouponTaskBatch.ABANDONED) {
            // 看门狗已经把这批结算掉了，迟到消息不能再插券
            progress.deleteBatch(run.task.getId(), run.batch.getBatchNo());
            run.abandoned = true;
            return;
        }
        run.toIssue = new ArrayList<>(run.eligible.subList(0, Math.min(run.reserved, run.eligible.size())));
        for (int i = run.reserved; i < run.eligible.size(); i++) {
            run.fails.add(fail(run, run.eligible.get(i), CouponTaskFail.SOLD_OUT, "优惠券已发完"));
        }
    }

    /** 结算这批：失败明细落库、父失败核销、成功/回补数量、进度清理与两行运维日志。 */
    private void settleBatch(BatchRun run) {
        List<CouponTaskFail> fails = run.fails;
        fails.addAll(run.inserted.fails());
        if (run.task.getParentTaskId() != null && (!run.existing.isEmpty() || !run.toIssue.isEmpty())) {
            List<Long> resolved = new ArrayList<>(run.existing);
            run.toIssue.forEach(u -> resolved.add(u.userId()));
            failMapper.resolveBatch(run.task.getParentTaskId(), resolved, run.task.getId());
        }
        int success = run.existing.size() + run.inserted.issued();
        int newTotal = Math.max(0, success - run.initialExisting);
        int released = Math.max(0, run.reserved - newTotal);

        if (!fails.isEmpty()) failMapper.insertBatch(fails);
        batchService.done(run.batch, run.tpl.getId(), success, released);
        progress.deleteBatch(run.task.getId(), run.batch.getBatchNo());
        long tDone = System.nanoTime();

        int restoreRedis = Math.max(0, run.staged.size() - newTotal);
        stockService.restore(run.tpl.getId(), restoreRedis);
        log.info("[定向发券V2] 批次完成 taskId={} batch={} staged={} success={} failed={} reserved={} released={}",
                run.task.getId(), run.batch.getBatchNo(), run.staged.size(), success, fails.size(),
                run.reserved, released);
        log.info("[定向发券V2][profile] dispatch batch={} users={} setup={}ms members={}ms existing={}ms users={}ms counts={}ms reserve={}ms insert={}ms done={}ms total={}ms",
                run.batch.getBatchNo(), run.staged.size(), ms(run.t0, run.tSetup), ms(run.tSetup, run.tMembers),
                ms(run.tMembers, run.tExisting), ms(run.tExisting, run.tUsers), ms(run.tUsers, run.tCounts),
                ms(run.tCounts, run.tReserve), ms(run.tReserve, run.tInsert), ms(run.tInsert, tDone),
                ms(run.t0, tDone));
    }

    /** 任务已中断/取消时，把未完成批次按“实际已发数”结算，而不是无脑退全部预扣。 */
    private void settleAbandoned(CouponTask task, CouponTaskBatch batch, CouponTemplate tpl) {
        if (tpl == null) {
            batch.setStatus(CouponTaskBatch.ABANDONED);
            batchMapper.updateById(batch);
        } else {
            settlementService.abandon(task, batch, tpl.getId());
        }
        progress.deleteBatch(task.getId(), batch.getBatchNo());
    }

    /**
     * 看门狗：长时间没有进展的任务置为已中断。
     * 未完成批次先按实际已发数结算，再把 read_row 回退到最早未完成批次前一行，
     * 让“继续发放”能重新读到这批用户。
     */
    public void interrupt(Long taskId, String reason) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null) return;
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        List<CouponTaskBatch> pending = batchMapper.selectPendingList(taskId);
        int minFromRow = pending.stream()
                .map(CouponTaskBatch::getFromRow)
                .filter(java.util.Objects::nonNull)
                .min(Integer::compareTo)
                .orElse(0);

        // 先置 INTERRUPTED，reader 之后的 updateReadRow 会因为 status != RUNNING 而失效
        taskMapper.markInterrupted(taskId, reason);
        for (CouponTaskBatch batch : pending) {
            settleAbandoned(task, batch, tpl);
        }
        if (minFromRow > 0) {
            int startRow = task.getStartRow() == null ? 1 : task.getStartRow();
            taskMapper.setReadRow(taskId, Math.max(startRow - 1, minFromRow - 1));
        }
        stockService.clear(task.getTemplateId());
        progress.clear(taskId);
        log.warn("[定向发券V2] 任务中断 taskId={} reason={} pending={} rewindRow={}",
                taskId, reason, pending.size(), minFromRow);
    }

    /** 收尾屏障：读取完成 + 所有批次完成，才允许改终态。 */
    public void finalizeTask(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (!isRunning(task)) return;
        if (!progress.readerDone(taskId)) return;
        if (batchMapper.countUnfinished(taskId) > 0) return;

        int success = batchMapper.sumSuccess(taskId);
        int failed = failMapper.countOpenUsers(taskId);
        int total = task.getTotalCount() == null ? 0 : task.getTotalCount();
        if (success + failed != total) {
            failInconsistent(task, success, failed, total);
            return;
        }
        int status = terminalStatus(success, failed, total);

        taskMapper.finish(taskId, status, success, failed,
                task.getReadRow() == null ? 0 : task.getReadRow());
        notifyCouponTaskTerminal(task, status, success, failed);
        stockService.clear(task.getTemplateId());
        progress.clear(taskId);
        log.info("[定向发券V2] 收尾 taskId={} status={} success={} failed={}",
                taskId, status, success, failed);
    }

    /** 结果与名单不一致：任务失败，不按成功收尾。 */
    private void failInconsistent(CouponTask task, int success, int failed, int total) {
        taskMapper.fail(task.getId(), CouponTask.FAILED, "发券结果与名单不一致");
        notifyCouponTaskTerminal(task, CouponTask.FAILED, success, failed);
        log.error("[定向发券V2] 结果不一致 taskId={} success={} failed={} total={}",
                task.getId(), success, failed, total);
    }

    private static int terminalStatus(int success, int failed, int total) {
        if (failed == 0 && success == total) return CouponTask.SUCCESS;
        return success > 0 ? CouponTask.PARTIAL_SUCCESS : CouponTask.FAILED;
    }

    /**
     * 任务终态的商户通知。V2 是默认引擎（application.yml coupon.task.engine=v2），
     * 这里覆盖「全部成功 / 部分成功 / 失败」三种收尾；V1、解析失败、取消、看门狗中断
     * 各自落终态，本期没有逐一挂钩（见交付报告）。
     * <p>
     * 通知是旁路：service 内部吞异常，不会让终态回滚或重复消费。
     */
    private void notifyCouponTaskTerminal(CouponTask task, int status, int success, int failed) {
        if (status == CouponTask.FAILED) {
            notificationService.notifyCouponTaskFailed(task.getMerchantId(), task.getId(),
                    task.getTitle(), success, failed);
        } else {
            notificationService.notifyCouponTaskDone(task.getMerchantId(),
                    new MerchantNotificationService.CouponTaskDoneNotice(task.getId(), task.getTitle(),
                            status == CouponTask.PARTIAL_SUCCESS, success, failed));
        }
    }

    private List<CouponTaskStageUser> parse(Set<String> members) {
        List<CouponTaskStageUser> result = new ArrayList<>(members.size());
        for (String member : members) {
            int idx = member.indexOf(':');
            if (idx <= 0) continue;
            try {
                result.add(new CouponTaskStageUser(Integer.parseInt(member.substring(0, idx)),
                        Long.parseLong(member.substring(idx + 1))));
            } catch (NumberFormatException ignored) {
                // 脏 member 跳过，不影响其他用户
            }
        }
        return result;
    }

    private CouponTaskFail fail(BatchRun run, CouponTaskStageUser user, String code, String reason) {
        CouponTaskFail f = new CouponTaskFail();
        f.setId(IdWorker.getId());
        f.setTaskId(run.task.getId());
        f.setRootTaskId(run.task.getRootTaskId());
        f.setMerchantId(run.task.getMerchantId());
        f.setBatchNo(run.batch.getBatchNo());
        f.setUserId(user.userId());
        f.setRowNo(user.rowNo());
        f.setInputValue(String.valueOf(user.userId()));
        f.setReasonCode(code);
        f.setReason(reason);
        f.setAttemptCount(1);
        f.setStatus(CouponTaskFail.OPEN);
        return f;
    }

    private static boolean isRunning(CouponTask task) {
        return task != null && task.getStatus() != null && task.getStatus() == CouponTask.RUNNING;
    }

    private static boolean isSettled(CouponTaskBatch batch) {
        return batch.getStatus() != null
                && (batch.getStatus() == CouponTaskBatch.DONE
                || batch.getStatus() == CouponTaskBatch.ABANDONED);
    }

    private static long ms(long from, long to) {
        return (to - from) / 1_000_000;
    }

    /** 一批的编排状态：任务/批次/暂存、受众数据、待发与失败、分段耗时。 */
    private static final class BatchRun {

        private final CouponTask task;
        private final CouponTaskBatch batch;
        private final CouponTemplate tpl;
        private final List<CouponTaskStageUser> staged;
        private final List<CouponTaskFail> fails = new ArrayList<>();
        private long t0;
        private long tSetup;
        private long tMembers;
        private List<Long> userIds;
        private Set<Long> existing = new HashSet<>();
        private Map<Long, User> users;
        private Map<Long, Integer> owned;
        private int limit;
        private int initialExisting;
        private final List<CouponTaskStageUser> eligible = new ArrayList<>();
        private int reserved;
        private List<CouponTaskStageUser> toIssue;
        private CouponTaskV2CouponIssuer.InsertResult inserted;
        private boolean abandoned;
        private long tExisting;
        private long tUsers;
        private long tCounts;
        private long tReserve;
        private long tInsert;

        private BatchRun(CouponTask task, CouponTaskBatch batch, CouponTemplate tpl,
                         List<CouponTaskStageUser> staged) {
            this.task = task;
            this.batch = batch;
            this.tpl = tpl;
            this.staged = staged;
        }
    }
}
