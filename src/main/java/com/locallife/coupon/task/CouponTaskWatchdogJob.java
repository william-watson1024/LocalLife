package com.locallife.coupon.task;

import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** RUNNING 超过 10 分钟没有进展 → INTERRUPTED，商家可以「继续发放」。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${coupon.task.enabled:true} && '${coupon.task.engine:v2}' == 'v2'")
public class CouponTaskWatchdogJob {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskV2DispatchService dispatchService;

    @Scheduled(fixedDelayString = "${coupon.task.watchdog-interval-ms:60000}",
            initialDelayString = "${coupon.task.watchdog-initial-delay-ms:60000}")
    public void scheduled() {
        try {
            for (CouponTask task : taskMapper.findStaleRunning(10, 20)) {
                dispatchService.interrupt(task.getId(), "执行超时，可继续发放");
            }
        } catch (RuntimeException e) {
            log.error("[定向发券V2] 看门狗异常", e);
        }
    }
}
