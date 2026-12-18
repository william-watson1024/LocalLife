package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.SeckillBucketMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
class SeckillBatchTemplateService {

    private final CouponTemplateMapper templateMapper;
    private final SeckillBucketMapper bucketMapper;

    /** 模板只在默认库查询，挂起用户库事务，避免将第二个数据源引入提交。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CouponTemplate find(Long templateId) {
        return templateMapper.selectById(templateId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public TemplateSnapshot load(Long templateId) {
        var tpl = find(templateId);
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

    /** 只读剩余量，不加锁；真正的扣减放到事务最后，缩短库存桶的持锁时间。 */
    int remaining(Long templateId, int bucketId) {
        Long remaining = bucketMapper.available(templateId, bucketId);
        return remaining == null ? 0 : Math.toIntExact(Math.max(0, remaining));
    }

    /**
     * 扣减发行量，放在事务最后一步执行。
     * <p>
     * 条件 UPDATE 不成立时返回 false，调用方必须抛异常回滚整批，不能只跳过。
     */
    boolean deduct(Long templateId, int bucketId, int count) {
        return bucketMapper.deduct(templateId, bucketId, count) == 1;
    }

    record TemplateSnapshot(Long id, String title, int perUserLimit) {
    }
}
