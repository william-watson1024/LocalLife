package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * V2 分发阶段入口：批次消息 → 准备 → 执行（受众/预扣/写券）→ 结算 → 收尾。
 * <p>
 * 受众查询在 {@link CouponTaskV2AudienceService}，写券在 {@link CouponTaskV2CouponIssuer}，
 * 批次准备/执行/结算与任务终态分别拆在同包协作者里；这里只保留消息级编排和看门狗中断入口。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskV2DispatchService {

    private final CouponTaskV2BatchPreparer preparer;
    private final CouponTaskV2BatchRunner runner;
    private final CouponTaskV2BatchSettler settler;
    private final CouponTaskV2TaskLifecycle lifecycle;

    public void handle(CouponTaskDispatchMessage message) {
        if (message.end()) {
            lifecycle.finalizeTask(message.taskId());
            return;
        }
        handleBatch(message);
    }

    private void handleBatch(CouponTaskDispatchMessage message) {
        CouponTaskV2BatchRun run = preparer.prepare(message);
        if (run == null) {
            return;
        }
        if (!runner.run(run)) {
            return;
        }
        settler.settle(run);
        lifecycle.finalizeTask(run.task.getId());
    }

    /** 看门狗中断入口；分发阶段仍作为 V2 任务的对外入口，具体收尾在 lifecycle。 */
    public void interrupt(Long taskId, String reason) {
        lifecycle.interrupt(taskId, reason);
    }
}
