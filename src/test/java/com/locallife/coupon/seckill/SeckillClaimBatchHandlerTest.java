package com.locallife.coupon.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.shard.ShardRule;
import com.locallife.coupon.entity.CouponClaim;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MQ 批量消费的分组与收尾：一批消息按 (templateId, 物理片) 分组后复用批量 writer。
 * <p>
 * 分组是这条路线的全部难点：一条批量 INSERT 不能跨片，所以同一批里出现多个片必须拆成多个事务。
 */
class SeckillClaimBatchHandlerTest {

    private static final long TEMPLATE_ID = 88L;

    private final ObjectMapper mapper = new ObjectMapper();
    private SeckillBatchWriter writer;
    private SeckillCompensationService compensation;
    private SeckillClaimBatchHandler handler;

    @BeforeEach
    void setUp() {
        writer = mock(SeckillBatchWriter.class);
        compensation = mock(SeckillCompensationService.class);
        handler = new SeckillClaimBatchHandler(mapper, writer, compensation);
    }

    @Test
    @DisplayName("同片消息合成一批：只调一次 persist，shard 由 userId 算出")
    void groupsMessagesOfSameShard() {
        when(writer.persist(any())).thenReturn(List.of(claim("claim-a"), claim("claim-b")));

        assertTrue(handler.handle(List.of(json(1L, "claim-a"), json(65L, "claim-b"))));

        ArgumentCaptor<SeckillClaimBatch> captor = ArgumentCaptor.forClass(SeckillClaimBatch.class);
        verify(writer, times(1)).persist(captor.capture());
        assertEquals(TEMPLATE_ID, captor.getValue().templateId());
        assertEquals(shardOf(1L), captor.getValue().shard());
        assertEquals(2, captor.getValue().messages().size());
    }

    @Test
    @DisplayName("跨片消息拆成两批：两次 persist，各自 shard 正确")
    void splitsMessagesOfDifferentShards() {
        when(writer.persist(any()))
                .thenReturn(List.of(claim("claim-a")))
                .thenReturn(List.of(claim("claim-b")));

        assertTrue(handler.handle(List.of(json(1L, "claim-a"), json(2L, "claim-b"))));

        ArgumentCaptor<SeckillClaimBatch> captor = ArgumentCaptor.forClass(SeckillClaimBatch.class);
        verify(writer, times(2)).persist(captor.capture());
        List<Integer> shards = captor.getAllValues().stream().map(SeckillClaimBatch::shard).toList();
        assertEquals(List.of(shardOf(1L), shardOf(2L)), shards);
    }

    @Test
    @DisplayName("坏消息跳过，其余照常落库")
    void skipsMalformedMessages() {
        when(writer.persist(any())).thenReturn(List.of(claim("claim-a")));

        assertTrue(handler.handle(List.of("not-json", json(1L, "claim-a"))));

        ArgumentCaptor<SeckillClaimBatch> captor = ArgumentCaptor.forClass(SeckillClaimBatch.class);
        verify(writer, times(1)).persist(captor.capture());
        assertEquals(1, captor.getValue().messages().size());
    }

    @Test
    @DisplayName("落库后逐条回写终态，用各自的 claimId 与 attemptId")
    void finishesEveryMessageAfterPersist() {
        when(writer.persist(any())).thenReturn(List.of(claim("claim-a"), claim("claim-b")));

        handler.handle(List.of(json(1L, "claim-a"), json(65L, "claim-b")));

        verify(compensation).finishClaim(any(), org.mockito.ArgumentMatchers.eq("claim-a"),
                org.mockito.ArgumentMatchers.eq("attempt-claim-a"));
        verify(compensation).finishClaim(any(), org.mockito.ArgumentMatchers.eq("claim-b"),
                org.mockito.ArgumentMatchers.eq("attempt-claim-b"));
    }

    @Test
    @DisplayName("整批落库失败：需要重投，且不恐慌掉其他分组")
    void returnsRetryWhenPersistFails() {
        when(writer.persist(any()))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(List.of(claim("claim-b")));

        assertFalse(handler.handle(List.of(json(1L, "claim-a"), json(2L, "claim-b"))));

        verify(compensation).finishClaim(any(), org.mockito.ArgumentMatchers.eq("claim-b"),
                org.mockito.ArgumentMatchers.eq("attempt-claim-b"));
    }

    @Test
    @DisplayName("空批直接成功，不碰 writer")
    void emptyBatchIsNoop() {
        assertTrue(handler.handle(List.of()));
        verify(writer, never()).persist(any());
    }

    @Test
    void refundsOnlyTheDuplicateReservationBeforeItsAttemptIsCleared() {
        CouponClaim winner = claim("c");
        winner.setAttemptId("winner");
        winner.setUserId(32L);
        when(writer.persist(any())).thenReturn(List.of(winner));

        assertTrue(handler.handle(List.of(json(32L, "c"))));

        var order = org.mockito.Mockito.inOrder(compensation);
        order.verify(compensation).compensateAttempt(new SeckillAttemptCompensation(
                "attempt-c", "c", 32L, TEMPLATE_ID, "DUPLICATE", "increment"));
        order.verify(compensation).finishClaim(winner, "c", "attempt-c");
    }

    @Test
    void redeliveryOfWinningAttemptNeverRefundsIt() {
        when(writer.persist(any())).thenReturn(List.of(claim("c")));
        assertTrue(handler.handle(List.of(json(1L, "c"))));
        verify(compensation, never()).compensateAttempt(any());
    }

    private String json(Long userId, String claimId) {
        try {
            return mapper.writeValueAsString(new SeckillClaimMessage(claimId, "attempt-" + claimId,
                    userId, TEMPLATE_ID, 1000L, 2000L, 1, 1, 1L,
                    new BigDecimal("100.00"), new BigDecimal("20.00"), 7));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static CouponClaim claim(String claimId) {
        CouponClaim claim = new CouponClaim();
        claim.setClaimId(claimId);
        claim.setAttemptId("attempt-" + claimId);
        claim.setUserId(1L);
        claim.setTemplateId(TEMPLATE_ID);
        claim.setStatus(CouponClaim.SUCCESS);
        return claim;
    }

    private static int shardOf(Long userId) {
        return ShardRule.physicalShard(ShardRule.logicalShard(userId));
    }
}
