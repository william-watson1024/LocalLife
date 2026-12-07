package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.mapper.CouponClaimMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 领取状态查询：Redis 快速路径，miss 或停在 QUEUED/FAILED 时用 coupon_claim 兜底。
 * <p>
 * 只读，不在这里补偿、不改 Redis；真正收尾由 POST replay 或看门狗完成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillClaimStatusService {

    private final SeckillClaimStore claimStore;
    private final CouponClaimMapper claimMapper;

    public SeckillClaimStatus status(Long userId, String claimId) {
        CanonicalId id = CanonicalIds.required(claimId, "claimId");
        SeckillClaimState state = readCachedClaim(id.value());
        if (state != null) {
            return statusFromState(state, userId);
        }
        return statusFromDb(claimMapper.selectByClaimId(userId, id.value()), id.value(), userId);
    }

    private SeckillClaimState readCachedClaim(String claimId) {
        try {
            return claimStore.readClaim(claimId);
        } catch (RuntimeException e) {
            log.warn("[秒杀] 查询 claim 缓存失败 claimId={}", claimId, e);
            return null;
        }
    }

    private SeckillClaimStatus statusFromState(SeckillClaimState state, Long userId) {
        requireOwner(state.userId(), userId);
        // Redis 停在 QUEUED/FAILED 时也要让 GET 看到 MySQL 终态；缓存缺失时走 DB 分支。
        if (CouponSeckillService.SUCCESS.equals(state.status())) {
            return fromState(state);
        }
        CouponClaim db = claimMapper.selectByClaimId(userId, state.claimId());
        if (db == null) {
            return fromState(state);
        }
        requireOwner(db.getUserId(), userId);
        return fromDb(db);
    }

    private SeckillClaimStatus statusFromDb(CouponClaim claim, String requestedClaimId, Long userId) {
        if (claim == null) {
            return new SeckillClaimStatus(requestedClaimId, null, CouponSeckillService.UNKNOWN,
                    null, null, null);
        }
        requireOwner(claim.getUserId(), userId);
        return fromDb(claim);
    }

    private static void requireOwner(Long claimUserId, Long userId) {
        if (!userId.equals(claimUserId)) {
            throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
        }
    }

    private static SeckillClaimStatus fromState(SeckillClaimState state) {
        return new SeckillClaimStatus(state.claimId(), state.templateId(), state.status(),
                state.userCouponId(), state.reason(), state.claimCount());
    }

    /** DB 行才是权威：历史混合大小写时，返回库里实际的 claimId。 */
    private static SeckillClaimStatus fromDb(CouponClaim claim) {
        return new SeckillClaimStatus(claim.getClaimId(), claim.getTemplateId(),
                claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS
                        ? CouponSeckillService.SUCCESS : CouponSeckillService.FAILED,
                claim.getUserCouponId(), claim.getFailReason(), claim.getClaimCount());
    }
}
