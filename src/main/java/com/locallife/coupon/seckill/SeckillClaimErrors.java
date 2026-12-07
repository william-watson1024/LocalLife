package com.locallife.coupon.seckill;

/**
 * 秒杀入口的统一错误文案：缓存/DB 不可用时的“稍后再试”。
 * <p>
 * 预扣、回放、投递三处都会抛同一句，集中在这里避免文案分叉。
 */
final class SeckillClaimErrors {

    static final String UNAVAILABLE = "秒杀服务暂不可用，请稍后再试";

    private SeckillClaimErrors() {}
}
