package com.locallife.payment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.entity.ReconTask;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.job.ReconJob;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.ReconDiffMapper;
import com.locallife.payment.mapper.ReconTaskMapper;
import com.locallife.payment.service.ReconService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 对账任务：摘要落库、重复跳过、失败可重跑。
 * 用固定日期 2020-01-02，和真实数据隔离。
 */
@SpringBootTest
class ReconJobTest {

    private static final LocalDate BILL_DATE = LocalDate.of(2020, 1, 2);

    @Autowired ReconJob reconJob;
    @Autowired MockPaymentGateway gateway;
    @Autowired PaymentRecordMapper recordMapper;
    @Autowired ReconTaskMapper taskMapper;
    @Autowired ReconDiffMapper diffMapper;

    private final List<Long> recordIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        gateway.setBillFailure(false);
        for (Long id : recordIds) recordMapper.deleteById(id);
        recordIds.clear();
        diffMapper.delete(new LambdaQueryWrapper<ReconDiff>().eq(ReconDiff::getBillDate, BILL_DATE));
        taskMapper.delete(new LambdaQueryWrapper<ReconTask>().eq(ReconTask::getBillDate, BILL_DATE));
    }

    private void newLocal(String orderNo) {
        PaymentRecord record = new PaymentRecord();
        record.setOrderNo(orderNo);
        record.setChannel(MockPaymentGateway.CHANNEL);
        record.setChannelTradeNo("T-" + orderNo);
        record.setAmount(new BigDecimal("168.00"));
        record.setStatus(PaymentRecord.STATUS_OK);
        recordMapper.insert(record);
        recordIds.add(record.getId());
        recordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, record.getId())
                .set(PaymentRecord::getCreatedAt, BILL_DATE.atTime(10, 0)));
    }

    private ReconTask task() {
        return taskMapper.selectOne(new LambdaQueryWrapper<ReconTask>()
                .eq(ReconTask::getBillDate, BILL_DATE));
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("正常一轮：摘要落库，笔数对得上")
    void runWritesSummary() {
        newLocal("RJ-" + System.nanoTime());

        ReconService.Summary summary = reconJob.runFor(BILL_DATE);

        assertNotNull(summary);
        assertEquals(1, summary.channelCount());
        assertEquals(1, summary.localCount());
        assertEquals(0, summary.diffCount());

        ReconTask task = task();
        assertNotNull(task);
        assertEquals(ReconTask.SUCCESS, task.getStatus().intValue());
        assertEquals(1, task.getChannelCount().intValue());
        assertEquals(1, task.getLocalCount().intValue());
        assertEquals(0, task.getDiffCount().intValue());
    }

    @Test
    @DisplayName("同一天再跑：直接跳过，不重复执行")
    void secondRunIsSkipped() {
        newLocal("RJ-" + System.nanoTime());
        assertNotNull(reconJob.runFor(BILL_DATE));

        assertNull(reconJob.runFor(BILL_DATE), "第二次应该返回 null");

        Long count = taskMapper.selectCount(new LambdaQueryWrapper<ReconTask>()
                .eq(ReconTask::getBillDate, BILL_DATE));
        assertEquals(1L, count, "同一天只该有一条摘要");
    }

    @Test
    @DisplayName("拉账单失败：摘要标失败，下次能接管重跑")
    void failureThenRetry() {
        newLocal("RJ-" + System.nanoTime());
        gateway.setBillFailure(true);

        assertThrows(RuntimeException.class, () -> reconJob.runFor(BILL_DATE));
        ReconTask failed = task();
        assertEquals(ReconTask.FAILED, failed.getStatus().intValue());
        assertNotNull(failed.getMessage());

        gateway.setBillFailure(false);
        assertNotNull(reconJob.runFor(BILL_DATE), "失败过的账应该允许重跑");

        assertEquals(ReconTask.SUCCESS, task().getStatus().intValue());
    }
}
