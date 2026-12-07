package com.locallife.coupon.seckill;

import com.locallife.common.id.CanonicalId;

/**
 * 一次抢券请求的上下文：归一化后的 claimId、本次预扣的 attemptId、用户与券。
 * <p>
 * claimId 在入口只归一化一次；attemptId 每次请求新生成，缓存缺失后的重放才能与
 * 原成功请求的预扣分开回补。各协作者共用这一个不可变上下文，避免重复传参。
 */
record SeckillClaimContext(CanonicalId claimId, CanonicalId attemptId,
                           Long userId, Long templateId) {}
