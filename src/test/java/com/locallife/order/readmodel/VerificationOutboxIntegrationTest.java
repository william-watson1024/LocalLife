package com.locallife.order.readmodel;

import com.locallife.order.entity.OrderVerification;
import com.locallife.order.event.VerificationCompletedEvent;
import com.locallife.order.mapper.OrderVerificationMapper;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 仅在独立测试库启用，会主动运行一轮待办消费。 */
@SpringBootTest(properties = "merchant.verify.sync.initial-delay-ms=3600000")
@EnabledIfSystemProperty(named = "outbox.it", matches = "true")
class VerificationOutboxIntegrationTest {
    @Autowired TransactionTemplate tx;
    @Autowired OrderVerificationMapper ledger;
    @Autowired MerchantVerificationMapper model;
    @Autowired MerchantVerificationSyncJob job;
    @Autowired MerchantVerificationWriter writer;
    @Autowired ApplicationEventPublisher events;

    @ParameterizedTest
    @ValueSource(strings = {"0001", "0033"})
    void rollbackImmediateDeliveryAndRetryAcrossShards(String suffix) {
        String no = "QA" + UUID.randomUUID().toString().substring(0, 16) + suffix;
        OrderVerification row = new OrderVerification();
        row.setOrderNo(no);
        row.setVerifiedAt(LocalDateTime.now().minusDays(7).withNano(0));
        row.setMerchantId(1L);
        row.setStaffId(1L);
        row.setVoucherCode("12345678");
        row.setProductTitle("snapshot");
        row.setQuantity(1);
        row.setPayAmount(BigDecimal.TEN);
        try {
            tx.executeWithoutResult(status -> {
                ledger.insert(row);
                ledger.enqueue(no);
                events.publishEvent(new VerificationCompletedEvent(row));
                status.setRollbackOnly();
            });
            assertNull(ledger.snapshot(no));
            assertEquals(0, ledger.claim(no));
            assertNull(model.selectById(no));

            tx.executeWithoutResult(status -> {
                ledger.insert(row);
                ledger.enqueue(no);
                // 模拟提交后投影写入失败，账本仍保存完整快照。
                row.setProductTitle(null);
                events.publishEvent(new VerificationCompletedEvent(row));
            });
            assertNull(model.selectById(no));
            assertTrue(ledger.dueOrders(200).contains(no));
            job.tick();
            assertEquals("snapshot", model.selectById(no).getProductTitle());
            assertEquals(0, ledger.acknowledge(no));

            row.setProductTitle("snapshot");
            tx.executeWithoutResult(status -> {
                ledger.enqueue(no);
                events.publishEvent(new VerificationCompletedEvent(row));
            });
            assertEquals(0, ledger.claim(no));
            writer.apply(row);
            assertEquals(row.getVerifiedAt(), model.selectById(no).getVerifiedAt());
        } finally {
            ledger.acknowledge(no);
            model.deleteById(no);
            if (row.getId() != null) ledger.deleteById(row.getId());
        }
    }
}
