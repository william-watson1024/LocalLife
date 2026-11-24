package com.locallife.coupon.task;

import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 任务先落库再发 MQ；发送失败或 broker 抖动时，任务会停在 PENDING。
 * 这个兜底扫描把超过 60 秒还没被消费的 PENDING 任务重新投一次，CAS 保证不会双跑。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.task.enabled", havingValue = "true", matchIfMissing = true)
public class CouponTaskRecoveryJob {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskPublisher publisher;
    private final CouponTaskParseService parseService;

    @Scheduled(fixedDelayString = "${coupon.task.recovery-interval-ms:30000}",
            initialDelayString = "${coupon.task.recovery-initial-delay-ms:30000}")
    public void scheduled() {
        try {
            List<CouponTask> tasks = taskMapper.findPendingToDispatch(20);
            for (CouponTask task : tasks) {
                try {
                    publisher.publishExecuteById(task.getId());
                    log.info("[定向发券] 重投 PENDING 任务 taskId={}", task.getId());
                } catch (RuntimeException e) {
                    log.warn("[定向发券] 重投失败 taskId={}", task.getId(), e);
                }
            }
        } catch (RuntimeException e) {
            log.error("[定向发券] 恢复扫描异常", e);
        }

        try {
            // 解析线程随进程退出：超过 5 分钟还停在 PARSING 的任务重新解析
            for (CouponTask task : taskMapper.findStaleParsing(5, 20)) {
                if (parseService.submit(task.getId())) {
                    log.info("[定向发券] 重新提交 Excel 解析 taskId={}", task.getId());
                }
            }
        } catch (RuntimeException e) {
            log.error("[定向发券] 解析恢复扫描异常", e);
        }
    }
}
