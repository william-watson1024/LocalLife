package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 运营后台发券任务的统计口径：顶部指标卡和每行的“未处理失败数”。
 * <p>
 * 只做聚合与计数，不组装返回结构；失败任务列表、详情、失败明细都复用这里的口径，
 * 避免同一句 COUNT 在多个查询方法里各写一遍。
 */
@Service
@RequiredArgsConstructor
public class CouponTaskAdminStatsService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskFailMapper failMapper;

    /** 失败任务顶部指标：失败任务数、涉及商家数、最近 24h 失败任务数。 */
    public record AdminCouponTaskStats(long failedTasks, long merchants, long last24h) {}

    public AdminCouponTaskStats stats(Long merchantId, String keyword,
                                      LocalDateTime from, LocalDateTime to) {
        String kw = CouponTaskAdminFilters.normalizeKeyword(keyword);
        CouponTaskAdminFilters.validateRange(from, to);

        QueryWrapper<CouponTask> wrapper = new QueryWrapper<CouponTask>()
                .select("COUNT(*) AS failed_tasks",
                        "COUNT(DISTINCT merchant_id) AS merchants",
                        "COALESCE(SUM(CASE WHEN finished_at >= DATE_SUB(NOW(), INTERVAL 24 HOUR) "
                                + "THEN 1 ELSE 0 END), 0) AS last_24h")
                .in("status", CouponTaskAdminFilters.FAILED_STATUSES);
        if (merchantId != null) wrapper.eq("merchant_id", merchantId);
        if (from != null) wrapper.ge("finished_at", from);
        if (to != null) wrapper.le("finished_at", to);
        if (kw != null) {
            wrapper.and(w -> w.like("task_no", kw).or().like("title", kw));
        }

        Map<String, Object> row = taskMapper.selectMaps(wrapper).stream()
                .findFirst().orElse(Map.of());
        return new AdminCouponTaskStats(
                number(row, "failed_tasks"), number(row, "merchants"), number(row, "last_24h"));
    }

    /** 列表批量统计每个任务的未处理用户级失败数；一次 GROUP BY，不随行数增加查询次数。 */
    Map<Long, Long> openFailCounts(List<CouponTask> tasks) {
        List<Long> ids = tasks.stream().map(CouponTask::getId)
                .filter(Objects::nonNull).toList();
        if (ids.isEmpty()) return Map.of();
        List<Map<String, Object>> rows = failMapper.selectMaps(new QueryWrapper<CouponTaskFail>()
                .select("task_id", "COUNT(*) AS cnt")
                .in("task_id", ids)
                .eq("status", CouponTaskFail.OPEN)
                .isNotNull("user_id")
                .groupBy("task_id"));
        Map<Long, Long> result = new HashMap<>(rows.size());
        for (Map<String, Object> row : rows) {
            Object taskId = row.get("task_id");
            Object count = row.get("cnt");
            if (taskId instanceof Number t && count instanceof Number c) {
                result.put(t.longValue(), c.longValue());
            }
        }
        return result;
    }

    /** 详情：未处理的用户级失败数。 */
    long countOpenFail(Long taskId) {
        return failMapper.countOpenUsers(taskId);
    }

    /** 详情：已解决的失败数。 */
    long countResolvedFail(Long taskId) {
        return failMapper.countResolved(taskId);
    }

    private static long number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value instanceof Number n ? n.longValue() : 0L;
    }
}
