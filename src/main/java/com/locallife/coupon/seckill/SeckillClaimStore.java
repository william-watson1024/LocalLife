package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 领取状态在 Redis 里的存取：claim hash、attempt 恢复记录和活动 pending 队列。
 * <p>
 * claim hash 是 GET 的快速路径，attempt 记录保证重复预扣可以单独回补，
 * pending 是按活动存放的在途集合（member 为 attemptId）。三者都只是 DB 的投影，
 * 写入方必须按 DB 终态收尾，不能反过来用 Redis 决定发不发券。
 */
@Component
@RequiredArgsConstructor
public class SeckillClaimStore {

    private final StringRedisTemplate redis;

    @Value("${coupon.seckill.claim-ttl-hours:168}")
    private long claimTtlHours;

    public SeckillClaimState readClaim(String claimId) {
        Map<Object, Object> map = redis.opsForHash().entries(SeckillKeys.claimRaw(claimId));
        if (map.isEmpty()) return null;
        return new SeckillClaimState(
                claimId,
                SeckillRedisCodec.parseLong(map.get("userId")),
                SeckillRedisCodec.parseLong(map.get("templateId")),
                map.get("status") == null ? CouponSeckillService.QUEUED : String.valueOf(map.get("status")),
                map.get("reason") == null ? null : String.valueOf(map.get("reason")),
                SeckillRedisCodec.parseLong(map.get("userCouponId")),
                SeckillRedisCodec.parseInt(map.get("claimCount")),
                SeckillRedisCodec.string(map.get("attemptId")));
    }

    /** 按 attemptId 读取这次预扣的归属；claim hash 被删也能恢复。 */
    public SeckillAttempt claimAttempt(String attemptId) {
        Map<Object, Object> map = redis.opsForHash().entries(SeckillKeys.attemptRaw(attemptId));
        if (map.isEmpty()) return null;
        return new SeckillAttempt(
                attemptId,
                SeckillRedisCodec.string(map.get("claimId")),
                SeckillRedisCodec.parseLong(map.get("userId")),
                SeckillRedisCodec.parseLong(map.get("templateId")),
                SeckillRedisCodec.parseInt(map.get("claimCount")),
                SeckillRedisCodec.string(map.get("status")));
    }

    /** consumer 落库成功：claim 置 SUCCESS，清掉 reason，移走这次预扣的 pending。 */
    public void markSuccess(CouponClaim claim) {
        Map<String, String> fields = new HashMap<>();
        fields.put("status", CouponSeckillService.SUCCESS);
        fields.put("templateId", String.valueOf(claim.getTemplateId()));
        fields.put("userId", String.valueOf(claim.getUserId()));
        if (claim.getAttemptId() != null) {
            fields.put("attemptId", claim.getAttemptId());
        }
        if (claim.getUserCouponId() != null) {
            fields.put("userCouponId", String.valueOf(claim.getUserCouponId()));
        }
        if (claim.getClaimCount() != null) {
            fields.put("claimCount", String.valueOf(claim.getClaimCount()));
        }
        putClaimFields(claim.getClaimId(), fields);
        // 失败终态可能留下 reason；成功终态必须清掉，否则会出现 SUCCESS + TIMEOUT
        redis.opsForHash().delete(SeckillKeys.claimRaw(claim.getClaimId()), "reason");
        removePending(claim.getTemplateId(), pendingId(claim));
        if (claim.getAttemptId() != null) {
            deleteAttempt(claim.getAttemptId());
        }
    }

    /** claim 已是失败终态：只保证 Redis 状态一致，不动库存。 */
    public void markFailed(CouponClaim claim) {
        Map<String, String> fields = new HashMap<>();
        fields.put("status", CouponSeckillService.FAILED);
        fields.put("templateId", String.valueOf(claim.getTemplateId()));
        fields.put("userId", String.valueOf(claim.getUserId()));
        if (claim.getAttemptId() != null) {
            fields.put("attemptId", claim.getAttemptId());
        }
        if (claim.getFailReason() != null) {
            fields.put("reason", claim.getFailReason());
        }
        if (claim.getClaimCount() != null) {
            fields.put("claimCount", String.valueOf(claim.getClaimCount()));
        }
        putClaimFields(claim.getClaimId(), fields);
        removePending(claim.getTemplateId(), pendingId(claim));
        if (claim.getAttemptId() != null) {
            deleteAttempt(claim.getAttemptId());
        }
    }

    /** 清掉没有 DB 终态可对应的 claim key（历史别名/脏 pending）。 */
    public void discardClaim(String claimId) {
        redis.delete(SeckillKeys.claimRaw(claimId));
    }

    public void deleteAttempt(String attemptId) {
        redis.delete(SeckillKeys.attemptRaw(attemptId));
    }

    public Set<String> overduePending(Long templateId, long cutoffMillis, int limit) {
        return redis.opsForZSet().rangeByScore(SeckillKeys.pending(templateId), 0, cutoffMillis, 0, limit);
    }

    public Long pendingCount(Long templateId) {
        return redis.opsForZSet().zCard(SeckillKeys.pending(templateId));
    }

    public void removePending(Long templateId, String claimId) {
        redis.opsForZSet().remove(SeckillKeys.pending(templateId), claimId);
    }

    static String pendingId(CouponClaim claim) {
        return claim.getAttemptId() == null || claim.getAttemptId().isBlank()
                ? claim.getClaimId() : claim.getAttemptId();
    }

    private void putClaimFields(String claimId, Map<String, String> fields) {
        String key = SeckillKeys.claimRaw(claimId);
        redis.opsForHash().putAll(key, fields);
        redis.expire(key, claimTtlHours, TimeUnit.HOURS);
    }
}
