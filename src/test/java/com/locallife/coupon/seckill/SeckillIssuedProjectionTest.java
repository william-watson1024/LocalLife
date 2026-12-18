package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.SeckillBucketMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.mockito.Mockito.*;

class SeckillIssuedProjectionTest {
    @Test void publishOnlyCompleteCountsAndRestartPage() {
        var buckets = mock(SeckillBucketMapper.class);
        when(buckets.templateIds(0)).thenReturn(List.of(11L,12L));
        when(buckets.issued(11,0)).thenReturn(8L);
        when(buckets.issued(11,1)).thenReturn(9L);
        when(buckets.issued(12,0)).thenReturn(3L);
        when(buckets.issued(12,1)).thenReturn(null);
        var job = new SeckillIssuedProjection(buckets);
        job.refresh();
        job.refresh();
        verify(buckets,times(2)).project(11,17);
        verify(buckets,never()).project(eq(12L),anyLong());
    }
}
