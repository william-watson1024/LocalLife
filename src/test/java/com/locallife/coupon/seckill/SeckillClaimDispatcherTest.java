package com.locallife.coupon.seckill;

import com.locallife.common.id.CanonicalId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * 预扣成功后不再回查 coupon_claim：直接发 MQ。
 */
class SeckillClaimDispatcherTest {

    private static final long USER_ID = 7L;
    private static final long TEMPLATE_ID = 9L;
    private static final CanonicalId CLAIM_ID = CanonicalId.of("req-0001");
    private static final CanonicalId ATTEMPT_ID = CanonicalId.of("attempt-0001");

    private SeckillClaimPublisher publisher;
    private SeckillClaimLookup lookup;
    private SeckillClaimDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        publisher = mock(SeckillClaimPublisher.class);
        lookup = mock(SeckillClaimLookup.class);
        dispatcher = new SeckillClaimDispatcher(publisher, mock(SeckillTerminalService.class),
                mock(SeckillCompensationService.class), lookup);
    }

    @Test
    @DisplayName("预扣成功直接发 MQ，不再查 claim 终态")
    void preDeductedGoesStraightToMq() {
        SeckillPreDeductResult result = preDeducted();
        SeckillClaimContext context = new SeckillClaimContext(CLAIM_ID, ATTEMPT_ID, USER_ID, TEMPLATE_ID);

        SeckillStartResult out = dispatcher.dispatch(result, context);

        assertEquals("QUEUED", out.status());
        verify(publisher).send(result.message());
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
}
