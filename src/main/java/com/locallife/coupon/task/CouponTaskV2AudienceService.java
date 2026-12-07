package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V2 分发阶段的受众查询：这批用户里谁已经发过、用户是否可用、已领多少张、限领几张。
 * <p>
 * 分发主流程只做编排与写券，查询口径集中在这里；改“是否算已发/已领”的规则时只有这一处。
 */
@Component
@RequiredArgsConstructor
public class CouponTaskV2AudienceService {

    private final CouponTaskBatchMapper batchMapper;
    private final UserCouponMapper userCouponMapper;
    private final UserMapper userMapper;
    private final CouponTemplateMapper templateMapper;

    /**
     * 处理前同 root 已发过的用户。
     * 新 root 任务的第一次处理不可能有同 root 券，跳过 64 分片 UNION 查询；
     * 重试/续传/批次重投才需要查，避免重复扣库存和重复计数。
     */
    Set<Long> loadExisting(CouponTask task, CouponTaskBatch batch, List<Long> userIds) {
        Set<Long> existing = isFirstPass(task, batch)
                ? new HashSet<>()
                : new HashSet<>(userCouponMapper.selectExistingRootUsers(task.getRootTaskId(), userIds));
        markExistingCount(batch, existing.size());
        return existing;
    }

    Map<Long, User> loadUsers(List<Long> userIds) {
        Map<Long, User> users = new HashMap<>();
        if (userIds.isEmpty()) {
            return users;
        }
        for (User user : userMapper.selectByIds(userIds)) {
            users.put(user.getId(), user);
        }
        return users;
    }

    /**
     * 每个用户在本券下的已领数。
     * 本券首次发放时，模板在任务创建前没有任何券，逐用户已领数必然为 0；
     * 只有历史上发过（或重试/续传继承到 >0）才需要跨分片 COUNT。
     */
    Map<Long, Integer> loadOwned(CouponTask task, CouponTemplate tpl, List<Long> userIds) {
        boolean firstCampaign = task.getTemplateIssuedBefore() != null
                && task.getTemplateIssuedBefore() == 0;
        if (firstCampaign) {
            return Map.of();
        }
        return templateCounts(tpl.getId(), userIds);
    }

    static int limitOf(CouponTemplate tpl) {
        return tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1 ? 1 : tpl.getPerUserLimit();
    }

    /** 新 root 任务 + 未预扣 + PENDING：这才是第一次处理。 */
    private static boolean isFirstPass(CouponTask task, CouponTaskBatch batch) {
        return task.getParentTaskId() == null
                && (batch.getReservedCount() == null || batch.getReservedCount() == 0)
                && (batch.getStatus() == null || batch.getStatus() == CouponTaskBatch.PENDING);
    }

    /**
     * reserved_count 还是 0 说明这是第一次处理；先把“处理前已发人数”记下来。
     * 重试时 reserved_count 已经大于 0，不能覆盖，否则区分不出这次新发了多少。
     */
    private void markExistingCount(CouponTaskBatch batch, int size) {
        if (batch.getReservedCount() != null && batch.getReservedCount() != 0) {
            return;
        }
        batch.setExistingCount(size);
        batchMapper.updateById(batch);
    }

    private Map<Long, Integer> templateCounts(Long templateId, List<Long> userIds) {
        Map<Long, Integer> result = new HashMap<>();
        if (userIds.isEmpty()) return result;
        for (Map<String, Object> row : userCouponMapper.selectTemplateCounts(templateId, userIds)) {
            Object id = row.containsKey("userId") ? row.get("userId") : row.get("user_id");
            Object cnt = row.containsKey("cnt") ? row.get("cnt") : row.get("CNT");
            if (id != null && cnt != null) {
                result.put(((Number) id).longValue(), ((Number) cnt).intValue());
            }
        }
        return result;
    }
}
