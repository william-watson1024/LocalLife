package com.locallife.common.shard;

/** 按 user_id 算库：ds{物理片 / 32}。 */
public final class UserDatabaseAlgorithm extends AbstractShardAlgorithm<Long> {

    @Override
    protected Integer physicalShard(Long userId) {
        return userId == null ? null : ShardRule.physicalShard(ShardRule.logicalShard(userId));
    }

    @Override
    protected boolean database() {
        return true;
    }
}
