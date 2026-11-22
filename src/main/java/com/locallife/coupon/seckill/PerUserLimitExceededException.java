package com.locallife.coupon.seckill;

/**
 * consumer 在 DB 事务里数到用户已达限领时抛出。
 * <p>
 * 必须是运行时异常：让扣减发行量的 UPDATE 随事务一起回滚；
 * listener 捕获后另起事务写 FAILED claim，并补偿 Redis。
 */
public class PerUserLimitExceededException extends RuntimeException {

    private final int owned;

    public PerUserLimitExceededException(int owned) {
        super("per user limit exceeded, owned=" + owned);
        this.owned = owned;
    }

    public int getOwned() {
        return owned;
    }
}
