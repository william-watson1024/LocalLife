package com.locallife.common.shard;

/** 按 user_id 算表：&lt;逻辑表&gt;_{物理片 % 32}。 */
public final class UserTableAlgorithm extends AbstractShardAlgorithm<Long> {

    @Override
    protected Integer physicalShard(Long userId) {
        return userId == null ? null : ShardRule.physicalShard(ShardRule.logicalShard(userId));
    }

    @Override
    protected boolean database() {
        return false;
    }
}
