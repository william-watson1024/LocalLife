package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.SeckillBucketMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "coupon.seckill.enabled", havingValue = "true", matchIfMissing = true)
class SeckillIssuedProjection {
    private final SeckillBucketMapper buckets;
    private long cursor;

    @Scheduled(fixedDelayString = "${coupon.seckill.projection-ms:30000}", initialDelay = 30000)
    void refresh() {
        var ids = buckets.templateIds(cursor);
        for (long id : ids) {
            Long a = buckets.issued(id, 0);
            Long b = buckets.issued(id, 1);
            if (a != null && b != null) buckets.project(id, a + b);
            cursor = id;
        }
        if (ids.size() < 100) cursor = 0;
    }
}
