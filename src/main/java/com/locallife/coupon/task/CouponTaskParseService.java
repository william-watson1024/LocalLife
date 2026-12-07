package com.locallife.coupon.task;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

/**
 * 上传后的 Excel 异步解析入口：只负责把 taskId 提交到解析线程池。
 * <p>
 * 真正的解析、失败落库、PENDING 推进在 {@link CouponTaskParseWorker}；
 * 拆开是因为提交方（创建任务/恢复 job）只关心「有没有排上队」，不关心解析细节。
 */
@Slf4j
@Service
public class CouponTaskParseService {

    private final CouponTaskParseWorker worker;
    private final TaskExecutor executor;

    public CouponTaskParseService(CouponTaskParseWorker worker,
                                  @Qualifier("couponTaskParseExecutor") TaskExecutor executor) {
        this.worker = worker;
        this.executor = executor;
    }

    /** @return false 线程池队列已满 */
    public boolean submit(Long taskId) {
        try {
            executor.execute(() -> worker.parse(taskId));
            return true;
        } catch (TaskRejectedException e) {
            log.warn("[定向发券] Excel 解析队列已满 taskId={}", taskId);
            return false;
        }
    }
}
