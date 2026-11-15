package com.locallife.payment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.gateway.BillRow;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.ReconDiffMapper;
import com.locallife.payment.service.ReconService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 对账比对逻辑。全部用固定日期（2020-01-01），和真实数据隔离。
 */
@SpringBootTest
class ReconServiceTest {

    private static final LocalDate BILL_DATE = LocalDate.of(2020, 1, 1);

    @Autowired ReconService reconService;
    @Autowired PaymentRecordMapper recordMapper;
    @Autowired ReconDiffMapper diffMapper;

    private final List<Long> recordIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : recordIds) recordMapper.deleteById(id);
        recordIds.clear();
        diffMapper.delete(new LambdaQueryWrapper<ReconDiff>().eq(ReconDiff::getBillDate, BILL_DATE));
    }

    private PaymentRecord newLocal(String orderNo, String amount, LocalDateTime createdAt) {
        PaymentRecord record = new PaymentRecord();
        record.setOrderNo(orderNo);
        record.setChannel(MockPaymentGateway.CHANNEL);
        record.setChannelTradeNo("T-" + orderNo);
        record.setAmount(new BigDecimal(amount));
        record.setStatus(PaymentRecord.STATUS_OK);
        recordMapper.insert(record);
        recordIds.add(record.getId());
        recordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, record.getId())
                .set(PaymentRecord::getCreatedAt, createdAt));
        return record;
    }

    private BillRow bill(String orderNo, String amount, String status) {
        return new BillRow(orderNo, "T-" + orderNo, new BigDecimal(amount), status,
                BILL_DATE.atTime(10, 0));
    }

    private List<ReconDiff> diffs() {
        return diffMapper.selectList(new LambdaQueryWrapper<ReconDiff>()
                .eq(ReconDiff::getBillDate, BILL_DATE));
    }

    private String no(String prefix) {
        return prefix + System.nanoTime();
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("两边完全一致：零差异")
    void matchedHasNoDiff() {
        String orderNo = no("R-OK");
        newLocal(orderNo, "168.00", BILL_DATE.atTime(10, 0));

        ReconService.Summary summary = reconService.compare(
                MockPaymentGateway.CHANNEL, BILL_DATE, List.of(bill(orderNo, "168.00", "SUCCESS")));

        assertEquals(1, summary.channelCount());
        assertEquals(1, summary.localCount());
        assertEquals(0, summary.diffCount());
        assertTrue(diffs().isEmpty());
    }

    @Test
    @DisplayName("渠道有、本地无 → CHANNEL_ONLY")
    void channelOnly() {
        String orderNo = no("R-CH");

        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE,
                List.of(bill(orderNo, "168.00", "SUCCESS")));

        List<ReconDiff> diffs = diffs();
        assertEquals(1, diffs.size());
        assertEquals(ReconDiff.CHANNEL_ONLY, diffs.get(0).getType());
        assertEquals(orderNo, diffs.get(0).getOrderNo());
        assertNull(diffs.get(0).getLocalAmount());
        assertEquals(new BigDecimal("168.00"), diffs.get(0).getChannelAmount());
    }

    @Test
    @DisplayName("本地有、渠道无 → LOCAL_ONLY")
    void localOnly() {
        String orderNo = no("R-LC");
        newLocal(orderNo, "168.00", BILL_DATE.atTime(10, 0));

        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE, List.of());

        List<ReconDiff> diffs = diffs();
        assertEquals(1, diffs.size());
        assertEquals(ReconDiff.LOCAL_ONLY, diffs.get(0).getType());
        assertEquals(new BigDecimal("168.00"), diffs.get(0).getLocalAmount());
        assertNull(diffs.get(0).getChannelAmount());
    }

    @Test
    @DisplayName("金额差一分 → AMOUNT_MISMATCH，两边金额都记下来")
    void amountMismatch() {
        String orderNo = no("R-AM");
        newLocal(orderNo, "168.00", BILL_DATE.atTime(10, 0));

        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE,
                List.of(bill(orderNo, "167.99", "SUCCESS")));

        List<ReconDiff> diffs = diffs();
        assertEquals(1, diffs.size());
        assertEquals(ReconDiff.AMOUNT_MISMATCH, diffs.get(0).getType());
        assertEquals(new BigDecimal("168.00"), diffs.get(0).getLocalAmount());
        assertEquals(new BigDecimal("167.99"), diffs.get(0).getChannelAmount());
    }

    @Test
    @DisplayName("渠道说交易已关闭 → STATUS_MISMATCH")
    void statusMismatch() {
        String orderNo = no("R-ST");
        newLocal(orderNo, "168.00", BILL_DATE.atTime(10, 0));

        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE,
                List.of(bill(orderNo, "168.00", "CLOSED")));

        List<ReconDiff> diffs = diffs();
        assertEquals(1, diffs.size());
        assertEquals(ReconDiff.STATUS_MISMATCH, diffs.get(0).getType());
    }

    @Test
    @DisplayName("同一天跑两次：差异不会重复堆积")
    void rerunIsIdempotent() {
        String orderNo = no("R-RP");

        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE,
                List.of(bill(orderNo, "168.00", "SUCCESS")));
        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE,
                List.of(bill(orderNo, "168.00", "SUCCESS")));

        assertEquals(1, diffs().size(), "uk_diff 挡住了重复记录");
    }

    @Test
    @DisplayName("跨天：本地前一天入账、渠道算当天，不误报")
    void crossDayIsNotMisreported() {
        String orderNo = no("R-CD");
        // 23:59 入账，账单日算第二天
        newLocal(orderNo, "168.00", BILL_DATE.minusDays(1).atTime(23, 59));

        reconService.compare(MockPaymentGateway.CHANNEL, BILL_DATE,
                List.of(bill(orderNo, "168.00", "SUCCESS")));

        assertTrue(diffs().isEmpty(),
                "渠道有这笔、本地也找得到；本地那条不是当天入账，也不该被判成 LOCAL_ONLY");
    }
}
