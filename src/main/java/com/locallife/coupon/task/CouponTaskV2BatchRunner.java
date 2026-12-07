package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * V2 单批执行：取受众数据、逐人筛资格、预扣库存、写券。
 * <p>
 * 受众查询口径在 {@link CouponTaskV2AudienceService}，资格判定在
 * {@link CouponTaskV2AudienceSelector}，预扣在 {@link CouponTaskV2QuotaReserver}，
 * 写券在 {@link CouponTaskV2CouponIssuer}；这里只按顺序把它们串起来。
 */
@Component
@RequiredArgsConstructor
class CouponTaskV2BatchRunner {

    private final CouponTaskV2AudienceService audience;
    private final CouponTaskV2AudienceSelector selector;
    private final CouponTaskV2QuotaReserver quota;
    private final CouponTaskV2CouponIssuer issuer;

    /** @return false 表示台账已被看门狗结算，本消息到此为止 */
    boolean run(CouponTaskV2BatchRun run) {
        loadAudience(run);
        selector.select(run);
        quota.reserve(run);
        if (run.abandoned) {
            return false;
        }
        run.inserted = issuer.insert(run.task, run.tpl, run.batch.getBatchNo(), run.toIssue);
        run.tInsert = System.nanoTime();
        return true;
    }

    /** 受众数据一次取齐：已发、用户快照、已领数、限领；时间点用于 profile 日志。 */
    private void loadAudience(CouponTaskV2BatchRun run) {
        run.userIds = run.staged.stream().map(CouponTaskStageUser::userId).distinct().toList();
        run.existing = audience.loadExisting(run.task, run.batch, run.userIds);
        run.tExisting = System.nanoTime();
        run.initialExisting = run.batch.getExistingCount() == null ? 0 : run.batch.getExistingCount();
        run.users = audience.loadUsers(run.userIds);
        run.tUsers = System.nanoTime();
        run.owned = audience.loadOwned(run.task, run.tpl, run.userIds);
        run.tCounts = System.nanoTime();
        run.limit = CouponTaskV2AudienceService.limitOf(run.tpl);
    }
}
