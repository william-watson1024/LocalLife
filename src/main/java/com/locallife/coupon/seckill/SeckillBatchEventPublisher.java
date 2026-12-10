package com.locallife.coupon.seckill;

import com.locallife.coupon.event.CouponIssuedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class SeckillBatchEventPublisher {

    private final ApplicationEventPublisher events;

    void couponIssued(Long userId, Long couponId, Long templateId, String title) {
        events.publishEvent(new CouponIssuedEvent(userId, couponId, templateId, title));
    }
}
