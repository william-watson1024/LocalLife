package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.support.MerchantNotificationPort;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * V2 任务终态：收尾屏障、结果不一致失败与看门狗中断。
 * <p>
 * 收尾只改任务终态并做旁路通知/缓存清理；批次结算、读取进度分别由
 * {@link CouponTaskV2BatchSettler} 与 {@link CouponTaskProgressService} 负责。
 * 通知是旁路：端口内部吞异常，不会让终态回滚或重复消费。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class CouponTaskV2TaskLifecycle {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskProgressService progress;
    private final CouponTaskStockService stockService;
    private final CouponTaskV2BatchSettler settler;
    private final MerchantNotificationPort merchantNotifications;

    /**
     * 看门狗：长时间没有进展的任务置为已中断。
     * 未完成批次先按实际已发数结算，再把 read_row 回退到最早未完成批次前一行，
     * 让“继续发放”能重新读到这批用户。
     */
    void interrupt(Long taskId, String reason) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null) return;
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        List<CouponTaskBatch> pending = batchMapper.selectPendingList(taskId);
        int minFromRow = pending.stream()
                .map(CouponTaskBatch::getFromRow)
                .filter(Objects::nonNull)
                .min(Integer::compareTo)
                .orElse(0);

        // 先置 INTERRUPTED，reader 之后的 updateReadRow 会因为 status != RUNNING 而失效
        taskMapper.markInterrupted(taskId, reason);
        for (CouponTaskBatch batch : pending) {
            settler.abandon(task, batch, tpl);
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
    void finalizeTask(Long taskId) {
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
     */
    private void notifyCouponTaskTerminal(CouponTask task, int status, int success, int failed) {
        if (status == CouponTask.FAILED) {
            merchantNotifications.notifyCouponTaskFailed(task.getMerchantId(), task.getId(),
                    task.getTitle(), success, failed);
        } else {
            merchantNotifications.notifyCouponTaskDone(task.getMerchantId(),
                    new MerchantNotificationPort.CouponTaskDoneNotice(task.getId(), task.getTitle(),
                            status == CouponTask.PARTIAL_SUCCESS, success, failed));
        }
    }

    private static boolean isRunning(CouponTask task) {
        return task != null && task.getStatus() != null && task.getStatus() == CouponTask.RUNNING;
    }
}
