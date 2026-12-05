package com.locallife.settlement.job;

import com.locallife.settlement.service.MerchantSettlementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 结算任务：每天凌晨生成前一天的账单。
 * <p>
 * 默认 02:10，可通过 {@code settlement.job.cron} 调整，{@code settlement.job.enabled=false} 可整体关闭。
 * 生成逻辑是幂等的：{@code (merchant_id, period_date)} 唯一，已存在的账单（尤其是已打款的）跳过，
 * 所以进程重启、多实例同时跑、手工补跑都不会产生重复账单或覆盖打款状态。
 * <p>
 * 异常只记录日志，不向上抛：定时线程里抛出去也没人接，反而可能让调度器停止后续触发。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "settlement.job.enabled", havingValue = "true", matchIfMissing = true)
public class SettlementJob {

    private final MerchantSettlementService settlementService;

    @Scheduled(cron = "${settlement.job.cron:0 10 2 * * ?}")
    public void scheduled() {
        LocalDate periodDate = LocalDate.now().minusDays(1);
        try {
            settlementService.generateFor(periodDate);
        } catch (RuntimeException e) {
            log.error("[结算] 定时生成失败 period={}", periodDate, e);
        }
    }
}
