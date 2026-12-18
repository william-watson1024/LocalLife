package com.locallife.coupon.seckill;

import com.locallife.common.id.CanonicalId;
import com.locallife.common.security.AbuseGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 秒杀入口不再为“新 requestId”查 coupon_claim：缓存 miss 后直接走 abuse + Lua + MQ。
 */
class SeckillClaimIssuerTest {

    private static final long USER_ID = 7L;
    private static final long TEMPLATE_ID = 9L;
    private static final CanonicalId CLAIM_ID = CanonicalId.of("req-0001");
    private static final CanonicalId ATTEMPT_ID = CanonicalId.of("attempt-0001");

    private AbuseGuard abuseGuard;
    private SeckillClaimLookup lookup;
    private SeckillPreDeduct preDeduct;
    private SeckillClaimDispatcher dispatcher;
    private SeckillClaimIssuer issuer;
    private final SeckillBalancer balance = mock(SeckillBalancer.class);

    @Test void emptyBucketRetriesSameClaimAfterTransfer() {
        var waiting = new SeckillPreDeductResult(new long[]{6,7,0}, null, 0, null);
        var success = preDeducted();
        when(preDeduct.attempt(any())).thenReturn(waiting,success);
        issuer.claim(USER_ID,TEMPLATE_ID,CLAIM_ID.value());
        verify(balance).request(TEMPLATE_ID, USER_ID);
        verify(preDeduct,org.mockito.Mockito.times(2)).attempt(any());
        verify(dispatcher).dispatch(org.mockito.ArgumentMatchers.same(success),any());
    }

    @Test void lowWaterSchedulesWithoutSecondDeduction() {
        var value = new SeckillPreDeductResult(new long[]{1,500,1,2}, null, 0, null);
        when(preDeduct.attempt(any())).thenReturn(value);
        issuer.claim(USER_ID,TEMPLATE_ID,CLAIM_ID.value());
        verify(balance).afterClaim(TEMPLATE_ID,USER_ID,2);
        verify(preDeduct).attempt(any());
    }

    @Test void waitIsBounded() {
        var waiting = new SeckillPreDeductResult(new long[]{6,7,0}, null, 0, null);
        when(preDeduct.attempt(any())).thenReturn(waiting);
        issuer.claim(USER_ID,TEMPLATE_ID,CLAIM_ID.value());
        verify(preDeduct,org.mockito.Mockito.times(4)).attempt(any());
        verify(dispatcher).dispatch(org.mockito.ArgumentMatchers.same(waiting),any());
    }

    @BeforeEach
    void setUp() {
        abuseGuard = mock(AbuseGuard.class);
        lookup = mock(SeckillClaimLookup.class);
        preDeduct = mock(SeckillPreDeduct.class);
        dispatcher = mock(SeckillClaimDispatcher.class);
        issuer = new SeckillClaimIssuer(abuseGuard, lookup, preDeduct, dispatcher, balance);
        ReflectionTestUtils.setField(issuer, "enabled", true);
    }

    @Test
    @DisplayName("缓存 miss 后不再查 DB 终态，直接预扣")
    void cacheMissDoesNotQueryClaimDb() {
        when(lookup.replayCached(any())).thenReturn(null);
        when(preDeduct.attempt(any())).thenReturn(preDeducted());
        when(dispatcher.dispatch(any(), any())).thenReturn(queued());

        issuer.claim(USER_ID, TEMPLATE_ID, CLAIM_ID.value());

        verify(lookup).replayCached(any());
        verifyNoMoreInteractions(lookup);
        verify(abuseGuard).checkCouponSeckill(USER_ID);
        verify(preDeduct).attempt(any());
        verify(dispatcher).dispatch(any(), any());
    }

    @Test
    @DisplayName("Redis claim 命中时直接回放，不预扣、不发 MQ")
    void cachedReplayShortCircuits() {
        SeckillStartResult replay = new SeckillStartResult(CLAIM_ID.value(), "SUCCESS", TEMPLATE_ID,
                100L, null, null);
        when(lookup.replayCached(any())).thenReturn(replay);

        issuer.claim(USER_ID, TEMPLATE_ID, CLAIM_ID.value());

        verifyNoInteractions(abuseGuard, preDeduct, dispatcher);
        verify(lookup).replayCached(any());
        verifyNoMoreInteractions(lookup);
    }

    private static SeckillPreDeductResult preDeducted() {
        SeckillMeta meta = new SeckillMeta(TEMPLATE_ID, 10L, 0L, 0L, 10, 1, 1L,
                new BigDecimal("100.00"), new BigDecimal("20.00"), 7);
        SeckillClaimMessage message = new SeckillClaimMessage(CLAIM_ID.value(), ATTEMPT_ID.value(),
                USER_ID, TEMPLATE_ID, 1000L, 2000L, 1, 1, 1L,
                new BigDecimal("100.00"), new BigDecimal("20.00"), 7);
        return new SeckillPreDeductResult(new long[]{1, 9, 1}, meta, 1000L, message);
    }

    private static SeckillStartResult queued() {
        return new SeckillStartResult(CLAIM_ID.value(), "QUEUED", TEMPLATE_ID, null, null, 9L);
    }
}
