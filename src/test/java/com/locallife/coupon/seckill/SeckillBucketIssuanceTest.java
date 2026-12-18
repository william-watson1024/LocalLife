package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponClaimMapper;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.SeckillBucketMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SeckillBucketIssuanceTest {
    @Mock CouponTemplateMapper templates;
    @Mock SeckillBucketMapper buckets;
    @Mock UserCouponMapper coupons;
    @Mock CouponClaimMapper claims;
    @Mock ApplicationEventPublisher events;
    @InjectMocks SeckillBatchTemplateService templateService;
    SeckillClaimWriter single;
    SeckillBatchWriter writer;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        single = new SeckillClaimWriter(templateService, coupons, claims, events);
        var store = new SeckillBatchStore(coupons, claims);
        var allocator = new SeckillBatchAllocator(
                templateService, store, new SeckillBatchEventPublisher(events));
        writer = new SeckillBatchWriter(store, allocator);
        when(templates.selectById(7L)).thenReturn(active());
    }

    @ParameterizedTest
    @CsvSource({"31,0", "32,1", "63,1", "64,0", "1024,0"})
    void batchDeductsOnlyNewClaimsInUserDatabase(long user, int bucket) {
        var first = message(user, 7);
        var second = message(user + 64, 7);
        var old = message(user + 128, 7);
        CouponClaim existing = SeckillBatchCouponFactory.claim(old, CouponClaim.SUCCESS, null, 42L, 1);
        when(claims.selectByClaimIds(any(), any())).thenReturn(List.of(existing));
        when(buckets.available(7L, bucket)).thenReturn(2L);
        when(buckets.deduct(7L, bucket, 2)).thenReturn(1);

        var results = writer.persist(new SeckillClaimBatch(7L, (int) (user % 64),
                List.of(first, first, second, old)));

        assertThat(results).extracting(CouponClaim::getStatus).containsOnly(CouponClaim.SUCCESS);
        assertThat(results.get(0)).isSameAs(results.get(1));
        assertThat(results.get(3)).isSameAs(existing);
        verify(buckets).available(7L, bucket);
        verify(buckets).deduct(7L, bucket, 2);
        verifyNoMoreInteractions(buckets);
        verify(coupons).insertBatch(argThat(list -> list.size() == 2));
        verify(templates, never()).remainingCount(any());
    }

    @ParameterizedTest
    @CsvSource({"31,7", "32,8", "33,7"})
    void inconsistentBatchIsRejectedBeforeDatabaseAccess(long user, long template) {
        assertThatThrownBy(() -> writer.persist(new SeckillClaimBatch(7L, 32,
                List.of(message(32, 7), message(user, template))))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(buckets, claims, coupons, templates);
    }

    @Test
    void batchRollbackWhenConditionalDeductionFails() {
        when(buckets.available(7L, 1)).thenReturn(1L);
        assertThatThrownBy(() -> writer.persist(new SeckillClaimBatch(7L, 32, List.of(message(32, 7)))))
                .isInstanceOf(IllegalStateException.class);
        var order = inOrder(coupons, claims, buckets);
        order.verify(coupons).insertBatch(any());
        order.verify(claims).insertBatch(any());
        order.verify(buckets).deduct(7L, 1, 1);
    }

    @Test
    void rechecksActivityBeforeBatchDeduction() {
        CouponTemplate disabled = active();
        disabled.setStatus(0);
        when(templates.selectById(7L)).thenReturn(active(), disabled);
        when(buckets.available(7L, 1)).thenReturn(1L);
        assertThatThrownBy(() -> writer.persist(new SeckillClaimBatch(7L, 32, List.of(message(32, 7)))))
                .isInstanceOf(IllegalStateException.class);
        verify(buckets, never()).deduct(anyLong(), anyInt(), anyInt());
    }

    @Test
    void onlyAvailableQuotaIsIssued() {
        when(buckets.available(7L, 1)).thenReturn(1L);
        when(buckets.deduct(7L, 1, 1)).thenReturn(1);
        var results = writer.persist(new SeckillClaimBatch(7L, 32, List.of(message(32, 7), message(96, 7))));
        assertThat(results).extracting(CouponClaim::getStatus).containsExactly(CouponClaim.SUCCESS, CouponClaim.FAILED);
        assertThat(results.get(1).getFailReason()).isEqualTo("SOLD_OUT");
        verify(buckets).deduct(7L, 1, 1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void singleUsesUserBucketAndDoesNotIssueOnZeroRows(int affected) {
        when(buckets.deduct(7L, 1, 1)).thenReturn(affected);
        var result = single.persist(message(32, 7));
        verify(buckets).deduct(7L, 1, 1);
        assertThat(result.getStatus()).isEqualTo(affected == 1 ? CouponClaim.SUCCESS : CouponClaim.FAILED);
        if (affected == 0) {
            assertThat(result.getFailReason()).isEqualTo("SOLD_OUT");
            verifyNoInteractions(coupons, events);
        }
    }

    @Test
    void expiredActivityNeverTouchesStock() {
        CouponTemplate expired = active();
        expired.setEndAt(LocalDateTime.now().minusMinutes(1));
        when(templates.selectById(7L)).thenReturn(expired);
        var msg = message(32, 7);
        assertThat(single.persist(msg).getFailReason()).isEqualTo("ENDED");
        var result = writer.persist(new SeckillClaimBatch(7L, 32, List.of(msg)));
        assertThat(result.getFirst().getStatus()).isEqualTo(CouponClaim.FAILED);
        verifyNoInteractions(buckets, coupons);
    }

    private static CouponTemplate active() {
        CouponTemplate template = new CouponTemplate();
        template.setId(7L);
        template.setStatus(1);
        template.setSaleMode(2);
        template.setPerUserLimit(1);
        return template;
    }

    private static SeckillClaimMessage message(long user, long template) {
        return new SeckillClaimMessage("claim" + user, "attempt" + user, user, template,
                System.currentTimeMillis(), 0, 1, 1, 3L, null, null, 1);
    }
}
