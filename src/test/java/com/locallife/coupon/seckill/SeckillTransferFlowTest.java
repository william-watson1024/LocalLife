package com.locallife.coupon.seckill;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class SeckillTransferFlowTest {
    final SeckillTransferLedger ledger = mock(SeckillTransferLedger.class);
    final SeckillTransferStock stock = mock(SeckillTransferStock.class);
    final RocketMQTemplate mq = mock(RocketMQTemplate.class);
    final SeckillTransferFlow flow = new SeckillTransferFlow(ledger, stock, mq);

    SeckillTransfer tx(String status) {
        return new SeckillTransfer("abc", 8L, 1, 7, status);
    }

    @Test void republishFromDurableDebit() {
        ReflectionTestUtils.setField(flow,"topic","coupon-seckill");
        var sent = mock(org.apache.rocketmq.client.producer.SendResult.class);
        when(sent.getSendStatus()).thenReturn(org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
        when(mq.syncSend("coupon-seckill:transfer","1:abc",1000L)).thenReturn(sent);
        flow.recover(tx("DEBITED"));
        verify(mq).syncSend("coupon-seckill:transfer","1:abc",1000L);
        verifyNoInteractions(stock);
    }

    @Test void failedFreezeCancelsBeforeRelease() {
        var t = tx("PREPARED");
        when(ledger.cancel(t)).thenReturn(true);
        flow.start(t, "epoch");
        var order = inOrder(ledger,stock);
        order.verify(ledger).prepare(t);
        order.verify(stock).freeze(t,"epoch");
        order.verify(ledger).cancel(t);
        order.verify(stock).settle(t,false);
        order.verify(ledger).finish(t);
        verifyNoInteractions(mq);
    }

    @Test void uncertainDebitLeavesFrozen() {
        var t = tx("PREPARED");
        when(stock.freeze(t,"epoch")).thenReturn(true);
        when(ledger.debit(t)).thenThrow(new IllegalStateException());
        assertThrows(IllegalStateException.class, () -> flow.start(t, "epoch"));
        verify(ledger, never()).cancel(any());
        verify(stock, never()).settle(any(),anyBoolean());
    }

    @Test void sendFailureLeavesDebitForOutbox() {
        var t = tx("PREPARED");
        ReflectionTestUtils.setField(flow,"topic","coupon-seckill");
        when(stock.freeze(t,"epoch")).thenReturn(true);
        when(ledger.debit(t)).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> flow.start(t,"epoch"));
        verify(mq).syncSend("coupon-seckill:transfer","1:abc",1000L);
        verify(ledger,never()).cancel(any());
        verify(stock,never()).settle(any(),anyBoolean());
    }

    @Test void receiverUsesDurableDebit() {
        var t = tx("DEBITED");
        when(ledger.find("abc",1)).thenReturn(t);
        flow.receive("1:abc");
        var order = inOrder(ledger,stock);
        order.verify(ledger).credit(t);
        order.verify(ledger).credited(t);
        order.verify(stock).settle(t,true);
        order.verify(ledger).finish(t);
    }

    @ParameterizedTest @ValueSource(strings={"DONE","PREPARED","CANCELLED"})
    void ignoreLateDelivery(String status) {
        when(ledger.find("abc",1)).thenReturn(tx(status));
        flow.receive("1:abc");
        verify(ledger,never()).credit(any());
        verifyNoInteractions(stock);
    }

    @Test void retryOnlyMissingStep() {
        var t = tx("CREDITED");
        flow.recover(t);
        verify(ledger,never()).credit(any());
        verify(stock).settle(t,true);
        verify(ledger).finish(t);
        verifyNoInteractions(mq);
    }

    @Test void staleScanCannotUndoDebit() {
        var t = tx("PREPARED");
        flow.recover(t);
        verify(ledger).cancel(t);
        verifyNoInteractions(stock);
    }

    @Test void cancelledCanResumeUnlock() {
        var t = tx("CANCELLED");
        flow.recover(t);
        verify(stock).settle(t,false);
        verify(ledger).finish(t);
    }
}
