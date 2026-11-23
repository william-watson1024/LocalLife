package com.locallife.common.shard;

/** 按订单号尾部的逻辑片算库：给「只有单号」的入口用（支付回调、退款、关单）。 */
public final class OrderNoDatabaseAlgorithm extends AbstractShardAlgorithm<String> {

    @Override
    protected Integer physicalShard(String orderNo) {
        return orderNo == null ? null : ShardRule.physicalShardOfOrderNo(orderNo);
    }

    @Override
    protected boolean database() {
        return true;
    }
}
