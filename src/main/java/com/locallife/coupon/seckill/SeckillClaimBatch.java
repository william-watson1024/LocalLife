package com.locallife.coupon.seckill;

import com.locallife.common.shard.ShardRule;

import java.util.List;

record SeckillClaimBatch(Long templateId, int shard, List<SeckillClaimMessage> messages) {
    SeckillClaimBatch {
        messages = List.copyOf(messages);
        for (SeckillClaimMessage msg : messages) {
            int actual = ShardRule.physicalShard(ShardRule.logicalShard(msg.userId()));
            if (actual != shard || !templateId.equals(msg.templateId())) {
                throw new IllegalArgumentException("同批发券必须属于同一个模板和物理分片");
            }
        }
    }

    int bucketId() {
        return shard / ShardRule.TABLES_PER_SCHEMA;
    }
}
