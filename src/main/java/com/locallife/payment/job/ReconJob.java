package com.locallife.payment.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.payment.entity.ReconTask;
import com.locallife.payment.gateway.BillRow;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.mapper.ReconTaskMapper;
import com.locallife.payment.service.ReconService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 对账任务：每天凌晨对前一天的账。
 * <p>
 * {@code recon_task} 既是摘要也是锁：{@code (bill_date, channel)} 唯一，
 * 两个实例同时跑只有一个插得进去。
 * 上次失败（或卡在「运行中」超过 10 分钟）的记录允许接管重跑。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "payment.recon.enabled", havingValue = "true", matchIfMissing = true)
public class ReconJob {

    private final ReconService reconService;
    private final ReconTaskMapper taskMapper;
    private final List<PaymentGateway> gateways;

    @Value("${payment.recon.channel:MOCK}")
    private String channel;

    @Value("${payment.recon.bill-date-offset:1}")
    private long offsetDays;

    @Value("${payment.recon.run-on-startup:false}")
    private boolean runOnStartup;

    @Scheduled(cron = "${payment.recon.cron:0 0 2 * * ?}")
    public void scheduled() {
        try {
            runFor(LocalDate.now().minusDays(offsetDays));
        } catch (RuntimeException e) {
            log.error("[对账] 本轮异常", e);
        }
    }

    /** 手工验收用：启动后立刻对一次，不用等到凌晨两点 */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!runOnStartup) {
            return;
        }
        try {
            runFor(LocalDate.now().minusDays(offsetDays));
        } catch (RuntimeException e) {
            log.warn("[对账] 启动补跑失败", e);
        }
    }

    /** 返回 null 表示这一天已经对过 / 正在对，没有重复执行 */
    public ReconService.Summary runFor(LocalDate billDate) {
        Long taskId = beginTask(billDate);
        if (taskId == null) {
            return null;
        }

        try {
            PaymentGateway gateway = gateways.stream()
                    .filter(g -> g.channel().equalsIgnoreCase(channel))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("支付渠道未配置：" + channel));

            List<BillRow> rows = gateway.downloadBill(billDate);
            ReconService.Summary summary = reconService.compare(channel, billDate, rows);

            finish(taskId, ReconTask.SUCCESS, summary, null);
            if (summary.diffCount() > 0) {
                log.warn("[对账] {} 发现 {} 笔差异，见 recon_diff", billDate, summary.diffCount());
            }
            return summary;
        } catch (RuntimeException e) {
            finish(taskId, ReconTask.FAILED, null, e.getMessage());
            throw e;
        }
    }

    private Long beginTask(LocalDate billDate) {
        ReconTask existing = taskMapper.selectOne(new LambdaQueryWrapper<ReconTask>()
                .eq(ReconTask::getBillDate, billDate)
                .eq(ReconTask::getChannel, channel));

        if (existing != null) {
            Integer status = existing.getStatus();
            if (status == null) {
                return null;
            }
            if (status == ReconTask.SUCCESS) {
                log.info("[对账] {} 已经对过，跳过", billDate);
                return null;
            }
            boolean alive = status == ReconTask.RUNNING
                    && existing.getUpdatedAt() != null
                    && existing.getUpdatedAt().isAfter(LocalDateTime.now().minusMinutes(10));
            if (alive) {
                log.info("[对账] {} 正在对账中，跳过", billDate);
                return null;
            }
            // 上次失败或卡住了：接管重跑
            taskMapper.update(null, new LambdaUpdateWrapper<ReconTask>()
                    .eq(ReconTask::getId, existing.getId())
                    .set(ReconTask::getStatus, ReconTask.RUNNING)
                    .set(ReconTask::getMessage, null));
            return existing.getId();
        }

        ReconTask task = new ReconTask();
        task.setBillDate(billDate);
        task.setChannel(channel);
        task.setChannelCount(0);
        task.setLocalCount(0);
        task.setDiffCount(0);
        task.setStatus(ReconTask.RUNNING);
        try {
            taskMapper.insert(task);
            return task.getId();
        } catch (DuplicateKeyException e) {
            log.info("[对账] {} 已被其它实例占位，跳过", billDate);
            return null;
        }
    }

    private void finish(Long taskId, int status, ReconService.Summary summary, String message) {
        LambdaUpdateWrapper<ReconTask> update = new LambdaUpdateWrapper<ReconTask>()
                .eq(ReconTask::getId, taskId)
                .set(ReconTask::getStatus, status)
                .set(ReconTask::getMessage, truncate(message));
        if (summary != null) {
            update.set(ReconTask::getChannelCount, summary.channelCount())
                    .set(ReconTask::getLocalCount, summary.localCount())
                    .set(ReconTask::getDiffCount, summary.diffCount());
        }
        taskMapper.update(null, update);
    }

    private String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= 500 ? text : text.substring(0, 500);
    }
}
