package com.locallife.coupon.task;

import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.user.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * V2 逐人判定：父任务已发过的核销父失败记录，用户不存在/不可用/超限领写失败表，
 * 其余进入待发。库存与写券都不在这里做。
 */
@Component
@RequiredArgsConstructor
class CouponTaskV2AudienceSelector {

    private final CouponTaskFailMapper failMapper;

    void select(CouponTaskV2BatchRun run) {
        for (CouponTaskStageUser user : run.staged) {
            if (run.existing.contains(user.userId())) {
                // 重试/续传时发现父任务其实已经发过：把父失败记录标记为已解决
                if (run.task.getParentTaskId() != null) {
                    failMapper.resolve(run.task.getParentTaskId(), user.userId(), run.task.getId());
                }
                continue;
            }
            User u = run.users.get(user.userId());
            if (u == null) {
                run.fails.add(fail(run, user, CouponTaskFailReason.USER_NOT_FOUND));
                continue;
            }
            if (u.getStatus() == null || u.getStatus() != 0) {
                run.fails.add(fail(run, user, CouponTaskFailReason.USER_DISABLED));
                continue;
            }
            if (run.owned.getOrDefault(user.userId(), 0) >= run.limit) {
                run.fails.add(fail(run, user, CouponTaskFailReason.LIMIT_REACHED));
                continue;
            }
            run.eligible.add(user);
        }
    }

    private static CouponTaskFail fail(CouponTaskV2BatchRun run, CouponTaskStageUser user,
                                       CouponTaskFailReason reason) {
        return CouponTaskFails.open(run.task, run.batch.getBatchNo(), user.userId(), user.rowNo(),
                reason);
    }
}
