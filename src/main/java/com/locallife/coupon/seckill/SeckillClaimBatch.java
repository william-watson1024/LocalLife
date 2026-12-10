package com.locallife.coupon.seckill;

import java.util.List;

record SeckillClaimBatch(Long templateId, int shard, List<SeckillClaimMessage> messages) {
}
