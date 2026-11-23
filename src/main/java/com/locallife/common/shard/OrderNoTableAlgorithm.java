package com.locallife.common.shard;

/** 按订单号尾部的逻辑片算表，配套 {@link OrderNoDatabaseAlgorithm}。 */
public final class OrderNoTableAlgorithm extends AbstractShardAlgorithm<String> {

    @Override
    protected Integer physicalShard(String orderNo) {
        return orderNo == null ? null : ShardRule.physicalShardOfOrderNo(orderNo);
    }

    @Override
    protected boolean database() {
        return false;
    }
}
