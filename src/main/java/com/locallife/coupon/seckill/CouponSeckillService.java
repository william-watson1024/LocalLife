package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 秒杀对外门面：活动预热、抢券和领取状态查询。
 * <p>
 * 具体实现按职责拆在同包协作类里：活动快照在 {@link SeckillMetaStore}、
 * 预扣编排在 {@link SeckillClaimIssuer}、状态查询在 {@link SeckillClaimStatusService}、
 * Redis 回补在 {@link SeckillCompensationService}，落库仍在 {@link SeckillClaimWriter}。
 * <p>
 * DB 是唯一权威：Redis 的库存/次数只是高并发下的前置闸门，任何不一致最多导致少发，
 * 不会导致超发——consumer 还要过 MySQL 条件 UPDATE 和用户计数。
 * <p>
 * claimId 一律先经过 {@link com.locallife.common.id.CanonicalId} 归一化后再进 Redis/MySQL，
 * 避免 Redis 大小写敏感、MySQL collation 大小写不敏感造成的「同一 ID 两个键」。
 */
@Service
@RequiredArgsConstructor
public class CouponSeckillService {

    public static final String QUEUED = "QUEUED";
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";
    public static final String UNKNOWN = "UNKNOWN";

    private final SeckillMetaStore metaStore;
    private final SeckillClaimIssuer claimIssuer;
    private final SeckillClaimStatusService claimStatusService;

    /** 把模板的库存、时间窗、限领和券快照写进 Redis；force 用于重新上架时覆盖旧库存。 */
    public void prepare(CouponTemplate tpl, boolean force) {
        metaStore.prepare(tpl, force);
    }

    /** 下架时只删活动快照；用户已领次数保留，重新上架后仍然限领。 */
    public void evict(Long templateId) {
        metaStore.evict(templateId);
    }

    /** 读活动快照；miss 时按需从 DB 重建。返回 null 表示不是可抢的秒杀券。 */
    public SeckillMeta readMeta(Long templateId, boolean prepareOnMiss) {
        return metaStore.readMeta(templateId, prepareOnMiss);
    }

    public SeckillStartResult claim(Long userId, Long templateId, String requestId) {
        return claimIssuer.claim(userId, templateId, requestId);
    }

    public SeckillClaimStatus status(Long userId, String claimId) {
        return claimStatusService.status(userId, claimId);
    }
}
