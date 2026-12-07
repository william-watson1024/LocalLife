package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * V2 读取启动前置：抢占读取权、校验券模板、按 DB 余量准备 Redis 库存。
 * <p>
 * 这些动作必须在读 Excel 之前完成；任何一项不满足都返回 null，由调用方直接退出。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class CouponTaskV2ReaderStart {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskStockService stockService;
    private final CouponTaskProgressService progress;

    /** 抢占读取权：终态/取消直接退出；PENDING 先 CAS 成 RUNNING；同一任务只允许一个读取者。 */
    CouponTask begin(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || task.terminal()) return null;
        if (task.getStatus() == CouponTask.PENDING) {
            if (taskMapper.markRunning(taskId) == 0) return null;
            task = taskMapper.selectById(taskId);
        }
        if (task.getStatus() == null || task.getStatus() == CouponTask.CANCELLED) return null;
        if (!progress.tryReaderLock(taskId)) {
            log.info("[定向发券V2] 已有读取者 taskId={}", taskId);
            return null;
        }
        return task;
    }

    /** 券模板不可用（下架/非定向券）时任务直接失败，不再进入读取。 */
    CouponTemplate requireUsableTemplate(CouponTask task) {
        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1
                || !Integer.valueOf(3).equals(tpl.getSaleMode())) {
            taskMapper.fail(task.getId(), CouponTask.FAILED, "券模板不可用");
            return null;
        }
        return tpl;
    }

    /** 有在途批次时保留缓存里的预扣；没有在途批次时按 DB 余量重建，修正崩溃窗口的重复扣减。 */
    void prepareStock(CouponTask task, CouponTemplate tpl) {
        int remaining = Math.max(0, nvl(tpl.getTotalCount()) - nvl(tpl.getIssuedCount()));
        if (batchMapper.selectPendingList(task.getId()).isEmpty()) {
            stockService.reset(tpl.getId(), remaining);
        } else {
            stockService.ensure(tpl.getId(), remaining);
        }
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }
}
