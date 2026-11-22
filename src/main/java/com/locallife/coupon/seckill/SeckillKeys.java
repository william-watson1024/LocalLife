package com.locallife.coupon.seckill;

import com.locallife.common.id.CanonicalId;

/**
 * 秒杀链路的 Redis key 约定。
 * <p>
 * 活动库存/用户次数/pending 都带模板 id；claim 是全局 key。
 * claimId 必须来自 {@link CanonicalId}，保证与 MySQL 的
 * {@code utf8mb4_0900_ai_ci} 查询使用同一个 ID 形态。
 * <p>
 * 当前单机 Redis；Lua 里跨了模板 key 和全局 claim/pending，上 Cluster 需要把
 * claim 拆到模板 slot 或把 Lua 拆两步，这个限制写在 741 文档里。
 */
public final class SeckillKeys {

    private static final String COUPON_PREFIX = "seckill:coupon:";
    private static final String CLAIM_PREFIX = "seckill:claim:";
    private static final String ATTEMPT_PREFIX = "seckill:attempt:";
    private static final String USERS_SUFFIX = ":users";
    private static final String PENDING_SUFFIX = ":pending";

    private SeckillKeys() {}

    public static String coupon(Long templateId) {
        return COUPON_PREFIX + templateId;
    }

    public static String users(Long templateId) {
        return COUPON_PREFIX + templateId + USERS_SUFFIX;
    }

    /** 每个活动自己的在途 claim 集合；一条残留只影响这张券，不阻塞全局对账。 */
    public static String pending(Long templateId) {
        return COUPON_PREFIX + templateId + PENDING_SUFFIX;
    }

    public static String claim(CanonicalId claimId) {
        return CLAIM_PREFIX + claimId.value();
    }

    /** 每次真实预扣一条记录；pending 的 member 就是 attemptId。 */
    public static String attempt(CanonicalId attemptId) {
        return ATTEMPT_PREFIX + attemptId.value();
    }

    /** 读取/清理历史或别名用的原始 key；新 key 必须走 {@link #claim(CanonicalId)}。 */
    public static String claimRaw(String claimId) {
        return CLAIM_PREFIX + claimId;
    }

    /** 只用于 pending 里历史/异常 attemptId 的清理。 */
    public static String attemptRaw(String attemptId) {
        return ATTEMPT_PREFIX + attemptId;
    }
}
