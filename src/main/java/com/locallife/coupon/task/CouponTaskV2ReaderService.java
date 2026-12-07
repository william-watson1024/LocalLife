package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * V2 读取阶段：只解析 Excel、扣 Redis 库存、把用户按批放进 Redis，然后发批次消息。
 * <p>
 * 真正写 DB 在 {@link CouponTaskV2DispatchService}，读取阶段不碰 user_coupon。
 * 启动前置、按批暂存、崩溃恢复分别拆在同包协作者里，这里只保留执行生命周期与读循环。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskV2ReaderService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskExcelService excelService;
    private final CouponTaskProgressService progress;
    private final CouponTaskPublisher publisher;
    private final CouponTaskService taskService;
    private final CouponTaskProperties properties;
    private final CouponTaskV2ReaderStart start;
    private final CouponTaskV2BatchStager stager;
    private final CouponTaskV2PendingRecovery recovery;

    public void execute(Long taskId) {
        CouponTask task = start.begin(taskId);
        if (task == null) {
            return;
        }
        try {
            CouponTemplate tpl = start.requireUsableTemplate(task);
            if (tpl == null) {
                return;
            }
            start.prepareStock(task, tpl);
            recovery.recover(task, tpl);
            readRows(task, tpl);
        } catch (CouponTaskV2ReaderCancelled e) {
            CouponTask latest = taskMapper.selectById(taskId);
            if (latest != null && latest.getStatus() == CouponTask.RUNNING) {
                taskMapper.fail(taskId, CouponTask.CANCELLED, "已取消");
            }
            log.info("[定向发券V2] 读取阶段取消 taskId={}", taskId);
        } catch (CouponTaskV2ReaderStopped e) {
            log.info("[定向发券V2] 任务已停止，读取退出 taskId={}", taskId);
        } catch (RuntimeException e) {
            // 不吞异常：让 RocketMQ 重投，从 task.read_row 继续
            log.error("[定向发券V2] 读取异常 taskId={}", taskId, e);
            throw e;
        } finally {
            progress.unlockReader(taskId);
        }
    }

    /** 从断点开始流式读 Excel，按 batchSize 切批：读满就 flush，最后剩下的补一次。 */
    private void readRows(CouponTask task, CouponTemplate tpl) {
        CouponTaskV2ReadState state = new CouponTaskV2ReadState(task, properties.getBatchSize());
        long tRead = System.nanoTime();
        log.info("[定向发券V2][profile] reader start taskId={} checkpoint={} startRow={}",
                task.getId(), state.checkpoint, state.startRow);

        excelService.read(taskService.pathOf(task), row -> stager.collect(task, tpl, state, row));
        stager.finish(task, tpl, state);

        log.info("[定向发券V2][profile] reader read-done taskId={} lastRow={} read={}ms",
                task.getId(), state.lastRow, ms(tRead, System.nanoTime()));
        progress.markReaderDone(task.getId());
        taskMapper.updateReadRow(task.getId(), state.lastRow);
        publisher.publishEnd(task);
        log.info("[定向发券V2] 读取完成 taskId={} readRow={}", task.getId(), state.lastRow);
    }

    private static long ms(long from, long to) {
        return (to - from) / 1_000_000;
    }
}
