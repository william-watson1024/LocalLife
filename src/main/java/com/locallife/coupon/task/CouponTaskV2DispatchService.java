package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import com.locallife.merchant.notification.MerchantNotificationService;
import com.locallife.notification.UserNotificationService;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V2 分发阶段：取一批用户，批量扣 DB 库存、按分片批量插 user_coupon、
 * 失败写失败表、回补库存，最后做收尾屏障。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskV2DispatchService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final UserMapper userMapper;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;
    private final CouponTaskBatchService batchService;
    private final CouponTaskBatchSettlementService settlementService;
    private final CouponTaskCouponWriter couponWriter;
    private final CouponTaskService taskService;
    private final MerchantNotificationService notificationService;
    private final UserNotificationService userNotifications;

    private record StageUser(int rowNo, long userId) {}

    public void handle(CouponTaskDispatchMessage message) {
        if (message.end()) {
            finalizeTask(message.taskId());
            return;
        }
        handleBatch(message);
    }

    private void handleBatch(CouponTaskDispatchMessage msg) {
        long t0 = System.nanoTime();
        CouponTask task = taskMapper.selectById(msg.taskId());
        if (task == null) return;
        CouponTaskBatch batch = batchMapper.selectByTaskBatch(task.getId(), msg.batchNo());
        if (batch == null) {
            log.warn("[定向发券V2] 批次台账不存在 taskId={} batch={}", task.getId(), msg.batchNo());
            return;
        }
        if (batch.getStatus() != null
                && (batch.getStatus() == CouponTaskBatch.DONE
                || batch.getStatus() == CouponTaskBatch.ABANDONED)) {
            return;
        }

        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (tpl == null) {
            settleAbandoned(task, batch, null);
            finalizeTask(task.getId());
            return;
        }

        if (task.getStatus() == null || task.getStatus() != CouponTask.RUNNING) {
            settleAbandoned(task, batch, tpl);
            finalizeTask(task.getId());
            return;
        }
        long tSetup = System.nanoTime();

        List<StageUser> staged = parse(progress.batchMembers(task.getId(), batch.getBatchNo()));
        if (staged.isEmpty()) {
            // 暂存丢失：不能按“空批次成功”处理，否则这批用户会被跳过。
            settleAbandoned(task, batch, tpl);
            finalizeTask(task.getId());
            return;
        }

        long tMembers = System.nanoTime();
        List<Long> userIds = staged.stream().map(StageUser::userId).distinct().toList();
        // 新 root 任务的第一次处理不可能有同 root 券，跳过 64 分片 UNION 查询；
        // 重试/续传/批次重投才需要查，避免重复扣库存和重复计数。
        boolean firstPass = task.getParentTaskId() == null
                && (batch.getReservedCount() == null || batch.getReservedCount() == 0)
                && (batch.getStatus() == null || batch.getStatus() == CouponTaskBatch.PENDING);
        Set<Long> existing = firstPass
                ? new HashSet<>()
                : new HashSet<>(userCouponMapper.selectExistingRootUsers(task.getRootTaskId(), userIds));
        long tExisting = System.nanoTime();
        // reserved_count 还是 0 说明这是第一次处理；先把“处理前已发人数”记下来。
        // 重试时 reserved_count 已经大于 0，不能覆盖，否则区分不出这次新发了多少。
        if (batch.getReservedCount() == null || batch.getReservedCount() == 0) {
            batch.setExistingCount(existing.size());
            batchMapper.updateById(batch);
        }
        int initialExisting = batch.getExistingCount() == null ? 0 : batch.getExistingCount();

        Map<Long, User> users = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (User user : userMapper.selectByIds(userIds)) users.put(user.getId(), user);
        }
        long tUsers = System.nanoTime();
        // 本券首次发放时，模板在任务创建前没有任何券，逐用户已领数必然为 0；
        // 只有历史上发过（或重试/续传继承到 >0）才需要跨分片 COUNT。
        boolean firstCampaign = task.getTemplateIssuedBefore() != null
                && task.getTemplateIssuedBefore() == 0;
        Map<Long, Integer> owned = firstCampaign ? Map.of() : templateCounts(tpl.getId(), userIds);
        long tCounts = System.nanoTime();
        int limit = tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1 ? 1 : tpl.getPerUserLimit();

        List<CouponTaskFail> fails = new ArrayList<>();
        List<StageUser> eligible = new ArrayList<>();
        for (StageUser user : staged) {
            if (existing.contains(user.userId())) {
                // 重试/续传时发现父任务其实已经发过：把父失败记录标记为已解决
                if (task.getParentTaskId() != null) {
                    failMapper.resolve(task.getParentTaskId(), user.userId(), task.getId());
                }
                continue;
            }
            User u = users.get(user.userId());
            if (u == null) {
                fails.add(fail(task, batch.getBatchNo(), user,
                        CouponTaskFail.USER_NOT_FOUND, "用户不存在"));
                continue;
            }
            if (u.getStatus() == null || u.getStatus() != 0) {
                fails.add(fail(task, batch.getBatchNo(), user,
                        CouponTaskFail.USER_DISABLED, "账号不可用"));
                continue;
            }
            if (owned.getOrDefault(user.userId(), 0) >= limit) {
                fails.add(fail(task, batch.getBatchNo(), user,
                        CouponTaskFail.LIMIT_REACHED, "已达领取上限"));
                continue;
            }
            eligible.add(user);
        }

        int reserved = batchService.reserve(batch, tpl.getId(), eligible.size());
        long tReserve = System.nanoTime();
        CouponTaskBatch latestBatch = batchMapper.selectById(batch.getId());
        if (latestBatch != null && latestBatch.getStatus() != null
                && latestBatch.getStatus() == CouponTaskBatch.ABANDONED) {
            // 看门狗已经把这批结算掉了，迟到消息不能再插券
            progress.deleteBatch(task.getId(), batch.getBatchNo());
            return;
        }
        List<StageUser> toIssue = new ArrayList<>(eligible.subList(0, Math.min(reserved, eligible.size())));
        for (int i = reserved; i < eligible.size(); i++) {
            fails.add(fail(task, batch.getBatchNo(), eligible.get(i),
                    CouponTaskFail.SOLD_OUT, "优惠券已发完"));
        }

        InsertResult inserted = insertCoupons(task, tpl, batch.getBatchNo(), toIssue);
        long tInsert = System.nanoTime();
        fails.addAll(inserted.fails());

        if (task.getParentTaskId() != null && (!existing.isEmpty() || !toIssue.isEmpty())) {
            List<Long> resolved = new ArrayList<>(existing);
            toIssue.forEach(u -> resolved.add(u.userId()));
            failMapper.resolveBatch(task.getParentTaskId(), resolved, task.getId());
        }

        int existingAtStart = existing.size();
        int success = existingAtStart + inserted.issued();
        int newTotal = Math.max(0, success - initialExisting);
        int released = Math.max(0, reserved - newTotal);

        if (!fails.isEmpty()) failMapper.insertBatch(fails);
        batchService.done(batch, tpl.getId(), success, released);
        progress.deleteBatch(task.getId(), batch.getBatchNo());
        long tDone = System.nanoTime();

        int restoreRedis = Math.max(0, staged.size() - newTotal);
        stockService.restore(tpl.getId(), restoreRedis);
        log.info("[定向发券V2] 批次完成 taskId={} batch={} staged={} success={} failed={} reserved={} released={}",
                task.getId(), batch.getBatchNo(), staged.size(), success, fails.size(), reserved, released);
        log.info("[定向发券V2][profile] dispatch batch={} users={} setup={}ms members={}ms existing={}ms users={}ms counts={}ms reserve={}ms insert={}ms done={}ms total={}ms",
                batch.getBatchNo(), staged.size(), ms(t0, tSetup), ms(tSetup, tMembers),
                ms(tMembers, tExisting), ms(tExisting, tUsers), ms(tUsers, tCounts),
                ms(tCounts, tReserve), ms(tReserve, tInsert), ms(tInsert, tDone),
                ms(t0, tDone));

        finalizeTask(task.getId());
    }

    private InsertResult insertCoupons(CouponTask task, CouponTemplate tpl, int batchNo,
                                       List<StageUser> users) {
        List<CouponTaskFail> fails = new ArrayList<>();
        if (users.isEmpty()) return new InsertResult(0, fails);
        Map<Long, StageUser> byUser = new HashMap<>();
        List<UserCoupon> coupons = new ArrayList<>(users.size());
        for (StageUser user : users) {
            byUser.put(user.userId(), user);
            coupons.add(build(task, tpl, user.userId(), batchNo));
        }

        int inserted = 0;
        boolean batchCommitted = false;
        try {
            // 64 个分片组放在一个事务里，只提交两次（两个库），避免 64 次 autocommit
            inserted = couponWriter.insertAll(coupons);
            batchCommitted = true;
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 批量入库失败，回退单条 taskId={} batch={}",
                    task.getId(), batchNo, e);
        }

        if (batchCommitted) {
            // writer 的事务已经在返回前提交：这时写用户「券到账」通知才是安全的。
            // 整批一条多行 INSERT（服务端切块），不在这里逐人往返默认库。
            notifyCouponReceived(tpl, coupons);
            return new InsertResult(inserted, fails);
        }

        int issued = 0;
        List<UserCoupon> issuedCoupons = new ArrayList<>();
        for (UserCoupon coupon : coupons) {
            try {
                userCouponMapper.insert(coupon);
                issued++;
                issuedCoupons.add(coupon);
            } catch (DuplicateKeyException dup) {
                // 重试/续传时这张券本来就在，通知也已经写过，不重复写
                issued++;
            } catch (RuntimeException one) {
                StageUser user = byUser.get(coupon.getUserId());
                fails.add(fail(task, batchNo, user,
                        CouponTaskFail.SYSTEM_ERROR, "入库失败"));
                log.warn("[定向发券V2] 单条插入失败 taskId={} userId={}",
                        task.getId(), coupon.getUserId(), one);
            }
        }
        notifyCouponReceived(tpl, issuedCoupons);
        return new InsertResult(issued, fails);
    }

    /**
     * 定向发券的「券到账」站内通知。
     * <p>
     * 通知是旁路：{@link UserNotificationService#pushCouponReceivedBatch} 内部吞异常，
     * 写失败只记日志，不会让已经入库的券回滚或让本批次重试。
     */
    private void notifyCouponReceived(CouponTemplate tpl, List<UserCoupon> coupons) {
        if (coupons.isEmpty()) return;
        List<UserNotificationService.CouponReceipt> receipts = new ArrayList<>(coupons.size());
        for (UserCoupon coupon : coupons) {
            receipts.add(new UserNotificationService.CouponReceipt(coupon.getUserId(), coupon.getId()));
        }
        try {
            userNotifications.pushCouponReceivedBatch(tpl.getId(), tpl.getTitle(), receipts);
        } catch (Exception e) {
            log.error("[定向发券V2] 写用户券到账通知失败 templateId={} size={}，不影响发券",
                    tpl.getId(), receipts.size(), e);
        }
    }

    private Map<Long, Integer> templateCounts(Long templateId, List<Long> userIds) {
        Map<Long, Integer> result = new HashMap<>();
        if (userIds.isEmpty()) return result;
        for (Map<String, Object> row : userCouponMapper.selectTemplateCounts(templateId, userIds)) {
            Object id = row.containsKey("userId") ? row.get("userId") : row.get("user_id");
            Object cnt = row.containsKey("cnt") ? row.get("cnt") : row.get("CNT");
            if (id != null && cnt != null) {
                result.put(((Number) id).longValue(), ((Number) cnt).intValue());
            }
        }
        return result;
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
        if (task == null || task.getStatus() == null || task.getStatus() != CouponTask.RUNNING) return;
        if (!progress.readerDone(taskId)) return;
        if (batchMapper.countUnfinished(taskId) > 0) return;

        int success = batchMapper.sumSuccess(taskId);
        int failed = failMapper.countOpenUsers(taskId);
        int total = task.getTotalCount() == null ? 0 : task.getTotalCount();
        int status;
        if (success + failed != total) {
            taskMapper.fail(taskId, CouponTask.FAILED, "发券结果与名单不一致");
            notifyCouponTaskTerminal(task, CouponTask.FAILED, success, failed);
            log.error("[定向发券V2] 结果不一致 taskId={} success={} failed={} total={}",
                    taskId, success, failed, total);
            return;
        }
        if (failed == 0 && success == total) status = CouponTask.SUCCESS;
        else if (success > 0) status = CouponTask.PARTIAL_SUCCESS;
        else status = CouponTask.FAILED;

        taskMapper.finish(taskId, status, success, failed,
                task.getReadRow() == null ? 0 : task.getReadRow());
        notifyCouponTaskTerminal(task, status, success, failed);
        stockService.clear(task.getTemplateId());
        progress.clear(taskId);
        log.info("[定向发券V2] 收尾 taskId={} status={} success={} failed={}",
                taskId, status, success, failed);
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
            notificationService.notifyCouponTaskDone(task.getMerchantId(), task.getId(),
                    task.getTitle(), status == CouponTask.PARTIAL_SUCCESS, success, failed);
        }
    }

    private List<StageUser> parse(Set<String> members) {
        List<StageUser> result = new ArrayList<>(members.size());
        for (String member : members) {
            int idx = member.indexOf(':');
            if (idx <= 0) continue;
            try {
                result.add(new StageUser(Integer.parseInt(member.substring(0, idx)),
                        Long.parseLong(member.substring(idx + 1))));
            } catch (NumberFormatException ignored) {
                // 脏 member 跳过，不影响其他用户
            }
        }
        return result;
    }

    private UserCoupon build(CouponTask task, CouponTemplate tpl, long userId, int batchNo) {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(IdWorker.getId());
        coupon.setUserId(userId);
        coupon.setTemplateId(tpl.getId());
        coupon.setMerchantId(tpl.getMerchantId());
        coupon.setThresholdAmount(tpl.getThresholdAmount());
        coupon.setDiscountAmount(tpl.getDiscountAmount());
        coupon.setStatus(0);
        coupon.setTaskId(task.getId());
        coupon.setRootTaskId(task.getRootTaskId());
        coupon.setBatchNo(batchNo);
        coupon.setExpireAt(LocalDateTime.now().plusDays(
                tpl.getValidDays() == null || tpl.getValidDays() < 1 ? 1 : tpl.getValidDays()));
        return coupon;
    }

    private CouponTaskFail fail(CouponTask task, int batchNo, StageUser user,
                                String code, String reason) {
        CouponTaskFail f = new CouponTaskFail();
        f.setId(IdWorker.getId());
        f.setTaskId(task.getId());
        f.setRootTaskId(task.getRootTaskId());
        f.setMerchantId(task.getMerchantId());
        f.setBatchNo(batchNo);
        f.setUserId(user.userId());
        f.setRowNo(user.rowNo());
        f.setInputValue(String.valueOf(user.userId()));
        f.setReasonCode(code);
        f.setReason(reason);
        f.setAttemptCount(1);
        f.setStatus(CouponTaskFail.OPEN);
        return f;
    }

    private static long ms(long from, long to) {
        return (to - from) / 1_000_000;
    }

    private record InsertResult(int issued, List<CouponTaskFail> fails) {}
}
