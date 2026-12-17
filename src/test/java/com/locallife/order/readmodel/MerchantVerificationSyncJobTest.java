package com.locallife.order.readmodel;

import com.locallife.order.entity.OrderVerification;
import com.locallife.order.mapper.OrderVerificationMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.Mockito.*;

class MerchantVerificationSyncJobTest {
    private final OrderVerificationMapper ledger = mock(OrderVerificationMapper.class);
    private final MerchantVerificationMapper model = mock(MerchantVerificationMapper.class);
    private final MerchantVerificationWriter writer = mock(MerchantVerificationWriter.class);
    private final MerchantVerificationSyncJob job = new MerchantVerificationSyncJob(writer, model, ledger);

    @Test
    void retryIsIndependentOfSweepAndOneBadRowCannotBlockOthers() {
        ReflectionTestUtils.setField(job, "batchSize", 200);
        when(ledger.dueOrders(200)).thenReturn(List.of("busy", "missing", "bad", "ok"));
        when(ledger.claim("missing")).thenReturn(1);
        when(ledger.claim("bad")).thenReturn(1);
        when(ledger.claim("ok")).thenReturn(1);
        when(ledger.snapshot("bad")).thenThrow(new IllegalStateException());
        var row = new OrderVerification();
        row.setVerifiedAt(LocalDateTime.now().minusDays(7));
        when(ledger.snapshot("ok")).thenReturn(row);
        job.tick();
        verify(ledger, never()).snapshot("busy");
        verify(writer).apply(row);
        verifyNoMoreInteractions(writer);
        verifyNoInteractions(model);
    }

    @Test
    void continuesBeyondFiftyPages() {
        ReflectionTestUtils.setField(job, "batchSize", 1);
        ReflectionTestUtils.setField(job, "lookbackDays", 2L);
        ReflectionTestUtils.setField(job, "fullSweepMs", 1800000L);
        LocalDateTime time = LocalDateTime.now().minusHours(1);
        when(ledger.selectSince(any(), any(), anyLong(), eq(1))).thenAnswer(i -> {
            long id = i.<Long>getArgument(2) + 1;
            if (id > 51) return List.of();
            OrderVerification row = new OrderVerification();
            row.setOrderNo("order" + id);
            row.setVerifiedAt(time);
            row.setId(id);
            return List.of(row);
        });
        job.onStartup();
        job.tick();
        verify(ledger).selectSince(any(), eq(time), eq(50L), eq(1));
        verify(writer, times(51)).apply(any());
    }
}
