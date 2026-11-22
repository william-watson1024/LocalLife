package com.locallife.coupon.seckill;

/**
 * 秒杀链路的 Redis key 约定。
 * <p>
 * 活动库存/用户次数都带模板 id，claim 和 pending 是全局的。当前单机 Redis，
 * Lua 里的多 key 不涉及 Cluster 跨槽；将来上 Cluster 时要把 claim/pending 拆到模板 slot，
 * 或者把 Lua 拆成「先占库存、后写 claim」两步，这个限制写在 741 文档里。
 */
public final class SeckillKeys {

    public static final String PENDING = "seckill:pending";

    private static final String COUPON_PREFIX = "seckill:coupon:";
    private static final String CLAIM_PREFIX = "seckill:claim:";
    private static final String USERS_SUFFIX = ":users";

    private SeckillKeys() {}

    public static String coupon(Long templateId) {
        return COUPON_PREFIX + templateId;
    }

    public static String users(Long templateId) {
        return COUPON_PREFIX + templateId + USERS_SUFFIX;
    }

    public static String claim(String claimId) {
        return CLAIM_PREFIX + claimId;
    }
}
