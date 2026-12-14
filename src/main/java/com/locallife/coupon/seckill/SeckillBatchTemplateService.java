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

    /** 只读剩余量，不加锁；真正的扣减放到事务最后，缩短模板行的持锁时间。 */
    int remaining(Long templateId) {
        Integer remaining = templateMapper.remainingCount(templateId);
        return Math.max(0, remaining == null ? 0 : remaining);
    }

    /**
     * 扣减发行量，放在事务最后一步执行。
     * <p>
     * 条件 UPDATE 不成立时返回 false，调用方必须抛异常回滚整批，不能只跳过。
     */
    boolean deduct(Long templateId, int count) {
        return templateMapper.deductIssuedCountForSeckillBatch(templateId, count) > 0;
    }

    record TemplateSnapshot(Long id, String title, int perUserLimit) {
    }
}
