package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.SeckillBucketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SeckillBucketInitTest {
    @Mock StringRedisTemplate redis;
    @Mock RedisScript<Long> script;
    @Mock SeckillBucketMapper buckets;
    @Mock SeckillTransferLedger ledger;
    @InjectMocks SeckillMetaStore store;
    private final CouponTemplate tpl = new CouponTemplate();

    @BeforeEach
    void setup() {
        tpl.setId(9L);
        tpl.setSaleMode(2);
        tpl.setStatus(1);
        tpl.setTotalCount(11);
        tpl.setIssuedCount(0);
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(1L);
    }

    @Test
    void activeTransferBlocksBothRebuildAndReconciliationAfterRedisLoss() {
        when(ledger.active(9)).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> store.prepare(tpl, false));
        verify(redis).execute(eq(script), anyList(), eq("abort"), anyString());
        assertFalse(store.reconcileStockAtomic(9L, new SeckillMetaStore.StockSnapshot(1, "r1")));
        verifyNoInteractions(buckets);
    }

    @Test
    void reconcileReadsBothBalancesAndPreservesOriginalRevision() {
        when(buckets.available(9, 0)).thenReturn(1L);
        when(buckets.available(9, 1)).thenReturn(6L);
        assertTrue(store.reconcileStockAtomic(9L, new SeckillMetaStore.StockSnapshot(7, "r1")));
        verify(redis).execute(eq(script), anyList(), eq("1"), eq("r1"), anyString(), eq("6"));
    }

    @ParameterizedTest
    @CsvSource({"11,6,5", "2,1,1", "1,1,0"})
    void freshTemplateSplitsOnce(int total, int first, int second) {
        tpl.setTotalCount(total);
        when(buckets.available(9, 0)).thenReturn(null, (long) first);
        when(buckets.available(9, 1)).thenReturn(null, (long) second);
        store.prepare(tpl, false);
        verify(buckets).init(9, 0, first);
        verify(buckets).init(9, 1, second);
    }

    @Test
    void rebuildUsesActualBalancesAfterTransfers() {
        tpl.setIssuedCount(3);
        when(buckets.available(9, 0)).thenReturn(1L);
        when(buckets.available(9, 1)).thenReturn(7L);
        store.prepare(tpl, true);
        verify(buckets, never()).init(anyLong(), anyInt(), anyInt());
        var args = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(2)).execute(eq(script), anyList(), args.capture());
        assertEquals("1", args.getValue()[0]);
        assertEquals("7", args.getValue()[11]);
        assertEquals(args.getAllValues().getFirst()[1], args.getValue()[10]);
    }

    @Test
    void missingHistoricalBucketRequiresMigration() {
        tpl.setIssuedCount(1);
        when(buckets.available(9, 0)).thenReturn(null);
        assertThrows(IllegalStateException.class, () -> store.prepare(tpl, false));
        verify(buckets, never()).init(anyLong(), anyInt(), anyInt());
        verify(redis).execute(eq(script), anyList(), eq("abort"), anyString());
    }
}
