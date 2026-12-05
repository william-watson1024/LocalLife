package com.locallife.settlement.job;

import com.locallife.settlement.service.SettlementExportTaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 结算导出任务 worker：每 5 秒领一条待处理任务。
 * <p>
 * 由 {@code settlement.export-task.enabled=false} 整体关闭；间隔/首次延迟分别由
 * {@code settlement.export-task.interval-ms} / {@code initial-delay-ms} 控制。
 * 任务领取用条件 UPDATE（0 → 1），多实例同时跑也只有一个实例真正执行同一条任务。
 * <p>
 * 启动后先做一次补偿：进程崩溃时可能留下停在「处理中」的任务，
 * 超过 {@code settlement.export-task.stale-minutes} 分钟没更新的会被重置为待处理，
 * 由下一轮重新领取。异常只记日志，不向上抛——定时线程里抛出去也没人接，还可能让调度停掉。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "settlement.export-task.enabled", havingValue = "true", matchIfMissing = true)
public class SettlementExportJob {

    private final SettlementExportTaskService exportTaskService;

    @Scheduled(fixedDelayString = "${settlement.export-task.interval-ms:5000}",
            initialDelayString = "${settlement.export-task.initial-delay-ms:10000}")
    public void scheduled() {
        try {
            exportTaskService.runOnce();
        } catch (RuntimeException e) {
            log.error("[结算导出] 本轮异常", e);
        }
    }

    /** 启动补偿：把上一个进程中断时停在「处理中」的任务放回待处理。 */
    @EventListener(ApplicationReadyEvent.class)
    public void resetStaleOnStartup() {
        try {
            exportTaskService.resetStaleTasks();
        } catch (RuntimeException e) {
            log.error("[结算导出] 启动重置超时任务失败", e);
        }
    }
}
