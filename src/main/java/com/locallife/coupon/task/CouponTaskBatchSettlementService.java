package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 中断任务时对未完成批次做结算：
 * - 已插入的券保留，不重复发；
 * - 只释放 reserved_count 里“确实没用到”的部分；
 * - 批次置 ABANDONED，读取断点回退后重读这一批。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskBatchSettlementService {

    private final CouponTaskBatchMapper batchMapper;
    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final CouponTaskProgressService progress;

    /** @return true 本次真正结算；false 批次已经被其他路径置 DONE */
    @Transactional
    public boolean abandon(CouponTask task, CouponTaskBatch batch, Long templateId) {
        int reserved = batch.getReservedCount() == null ? 0 : batch.getReservedCount();
        List<Long> userIds = parse(progress.batchMembers(task.getId(), batch.getBatchNo()));

        int success;
        int released;
        if (!userIds.isEmpty()) {
            Set<Long> existing = new HashSet<>(
                    userCouponMapper.selectExistingRootUsers(task.getRootTaskId(), userIds));
            int initial = batch.getExistingCount() == null ? 0 : batch.getExistingCount();
            success = existing.size();
            int newIssued = Math.max(0, success - initial);
            released = Math.max(0, reserved - newIssued);
        } else {
            // stage 丢失（Redis 淘汰）：按 task+batch 统计已落库数
            success = userCouponMapper.countByTaskBatch(task.getId(), batch.getBatchNo());
            released = Math.max(0, reserved - success);
        }

        int updated = batchMapper.update(null, new LambdaUpdateWrapper<CouponTaskBatch>()
                .eq(CouponTaskBatch::getId, batch.getId())
                .in(CouponTaskBatch::getStatus, CouponTaskBatch.PENDING, CouponTaskBatch.PROCESSING)
                .set(CouponTaskBatch::getStatus, CouponTaskBatch.ABANDONED)
                .set(CouponTaskBatch::getSuccessCount, success)
                .set(CouponTaskBatch::getReleasedCount, released));
        if (updated == 0) {
            log.info("[定向发券V2] 批次已不是待处理状态，跳过中断结算 taskId={} batch={}",
                    task.getId(), batch.getBatchNo());
            return false;
        }

        if (templateId != null && released > 0) {
            templateMapper.releaseIssuedCount(templateId, released);
        }
        batch.setStatus(CouponTaskBatch.ABANDONED);
        batch.setSuccessCount(success);
        batch.setReleasedCount(released);
        log.info("[定向发券V2] 中断结算 taskId={} batch={} reserved={} success={} released={}",
                task.getId(), batch.getBatchNo(), reserved, success, released);
        return true;
    }

    private List<Long> parse(Set<String> members) {
        List<Long> result = new ArrayList<>(members.size());
        for (String member : members) {
            int idx = member.indexOf(':');
            if (idx <= 0) continue;
            try {
                result.add(Long.parseLong(member.substring(idx + 1)));
            } catch (NumberFormatException ignored) {
                // 脏 member 跳过
            }
        }
        return result;
    }
}
