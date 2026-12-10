package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
class SeckillBatchTemplateService {

    private final CouponTemplateMapper templateMapper;

    TemplateSnapshot load(Long templateId) {
        var tpl = templateMapper.selectById(templateId);
        if (tpl == null || !Integer.valueOf(2).equals(tpl.getSaleMode())
                || tpl.getStatus() == null || tpl.getStatus() != 1) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        boolean onSale = (tpl.getStartAt() == null || !tpl.getStartAt().isAfter(now))
                && (tpl.getEndAt() == null || tpl.getEndAt().isAfter(now));
        return onSale ? new TemplateSnapshot(tpl.getId(), tpl.getTitle(),
                tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1
                        ? 1 : tpl.getPerUserLimit()) : null;
    }

    int issueCount(Long templateId, int eligible) {
        Integer remaining = templateMapper.remainingCount(templateId);
        int issueCount = Math.min(eligible, Math.max(0, remaining == null ? 0 : remaining));
        if (issueCount > 0
                && templateMapper.deductIssuedCountForSeckillBatch(templateId, issueCount) == 0) {
            return 0;
        }
        return issueCount;
    }

    record TemplateSnapshot(Long id, String title, int perUserLimit) {
    }
}
