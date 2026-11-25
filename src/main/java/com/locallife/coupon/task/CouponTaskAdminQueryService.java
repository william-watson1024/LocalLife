package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 运营后台的发券失败查询：失败任务列表、任务详情、失败明细分页。
 * <p>
 * 只读，不改任务状态；失败任务的口径是 coupon_task.status IN (2,4,5)，
 * 失败明细直接读 coupon_task_fail，不做跨库 join。
 */
@Service
@RequiredArgsConstructor
public class CouponTaskAdminQueryService {

    public static final List<Integer> FAILED_STATUSES = List.of(
            CouponTask.INTERRUPTED, CouponTask.PARTIAL_SUCCESS, CouponTask.FAILED);
    /** 单任务导出上限；先校验再写响应，避免响应提交后才发现超限。 */
    public static final int MAX_EXPORT = 50_000;

    private final CouponTaskMapper taskMapper;
    private final CouponTaskFailMapper failMapper;
    private final MerchantMapper merchantMapper;
    private final CouponTemplateMapper templateMapper;

    public record AdminCouponTaskView(
            CouponTask task,
            String taskId,
            String merchantName,
            String templateTitle,
            long openFailCount) {}

    public record AdminCouponTaskDetail(
            CouponTask task,
            String taskId,
            String parentTaskNo,
            String rootTaskNo,
            String merchantName,
            String templateTitle,
            long openFailCount,
            long resolvedFailCount) {}

    public record AdminCouponTaskStats(
            long failedTasks,
            long merchants,
            long last24h) {}

    public record AdminCouponTaskFailView(
            Integer rowNo,
            String userId,
            String inputValue,
            String reasonCode,
            String reason,
            Integer attemptCount,
            Integer status,
            String resolvedByTaskNo,
            LocalDateTime createdAt) {}

    public PageResult<AdminCouponTaskView> list(boolean failed, Integer status, Long merchantId,
                                                String keyword, LocalDateTime from, LocalDateTime to,
                                                PageQuery query) {
        String kw = normalizeKeyword(keyword);
        validateRange(from, to);
        validateTaskStatus(status);

        LambdaQueryWrapper<CouponTask> wrapper = new LambdaQueryWrapper<CouponTask>()
                .in(failed, CouponTask::getStatus, FAILED_STATUSES)
                .eq(status != null, CouponTask::getStatus, status)
                .eq(merchantId != null, CouponTask::getMerchantId, merchantId)
                .ge(from != null, CouponTask::getFinishedAt, from)
                .le(to != null, CouponTask::getFinishedAt, to)
                .orderByDesc(CouponTask::getUpdatedAt)
                .orderByDesc(CouponTask::getId);
        if (kw != null) {
            wrapper.and(w -> w.like(CouponTask::getTaskNo, kw).or().like(CouponTask::getTitle, kw));
        }

        Page<CouponTask> raw = taskMapper.selectPage(query.toPage(), wrapper);
        Map<Long, String> merchantNames = merchantNames(raw.getRecords());
        Map<Long, String> templateTitles = templateTitles(raw.getRecords());
        Map<Long, Long> openCounts = openFailCounts(raw.getRecords());

        Page<AdminCouponTaskView> out = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        out.setRecords(raw.getRecords().stream()
                .map(task -> new AdminCouponTaskView(
                        task,
                        String.valueOf(task.getId()),
                        merchantNames.getOrDefault(task.getMerchantId(), "商家 #" + task.getMerchantId()),
                        templateTitles.getOrDefault(task.getTemplateId(), "券 #" + task.getTemplateId()),
                        openCounts.getOrDefault(task.getId(), 0L)))
                .toList());
        return PageResult.of(out);
    }

    public AdminCouponTaskStats stats(Long merchantId, String keyword,
                                      LocalDateTime from, LocalDateTime to) {
        String kw = normalizeKeyword(keyword);
        validateRange(from, to);

        QueryWrapper<CouponTask> wrapper = new QueryWrapper<CouponTask>()
                .select("COUNT(*) AS failed_tasks",
                        "COUNT(DISTINCT merchant_id) AS merchants",
                        "COALESCE(SUM(CASE WHEN finished_at >= DATE_SUB(NOW(), INTERVAL 24 HOUR) "
                                + "THEN 1 ELSE 0 END), 0) AS last_24h")
                .in("status", FAILED_STATUSES);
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

    public AdminCouponTaskDetail detail(Long taskId) {
        CouponTask task = requireTask(taskId);
        long open = failMapper.countOpenUsers(taskId);
        long resolved = failMapper.selectCount(new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(CouponTaskFail::getStatus, CouponTaskFail.RESOLVED));
        return new AdminCouponTaskDetail(task, String.valueOf(task.getId()),
                task.getParentTaskId() == null ? null : "CT" + task.getParentTaskId(),
                task.getRootTaskId() == null ? null : "CT" + task.getRootTaskId(),
                merchantName(task.getMerchantId()),
                templateTitle(task.getTemplateId()), open, resolved);
    }

    public PageResult<AdminCouponTaskFailView> failures(Long taskId, Integer status, PageQuery query) {
        requireTask(taskId);
        Integer target = normalizeFailStatus(status);
        Page<CouponTaskFail> raw = failMapper.selectPage(query.toPage(),
                failWrapper(taskId, target)
                        .orderByAsc(CouponTaskFail::getRowNo)
                        .orderByAsc(CouponTaskFail::getId));
        Page<AdminCouponTaskFailView> out = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        out.setRecords(raw.getRecords().stream().map(this::toFailView).toList());
        return PageResult.of(out);
    }

    /**
     * 游标分页：按 (row_no,id) 做 keyset，首页 COUNT，后续页不再 COUNT。
     * total 为 null 表示不是首页；前端保留首页的 total 计算总页数。
     */
    public CursorPageResult<AdminCouponTaskFailView> failuresCursor(
            Long taskId, Integer status, String cursor, PageQuery query) {
        requireTask(taskId);
        Integer target = normalizeFailStatus(status);
        CouponTaskFailCursor after = CouponTaskFailCursor.decode(cursor);
        int size = query.sizeNo();

        Long total = after == null ? failMapper.selectCount(failWrapper(taskId, target)) : null;

        LambdaQueryWrapper<CouponTaskFail> wrapper = failWrapper(taskId, target);
        if (after != null) {
            wrapper.and(w -> w.gt(CouponTaskFail::getRowNo, after.rowNo())
                    .or(o -> o.eq(CouponTaskFail::getRowNo, after.rowNo())
                            .gt(CouponTaskFail::getId, after.id())));
        }
        wrapper.orderByAsc(CouponTaskFail::getRowNo)
                .orderByAsc(CouponTaskFail::getId)
                .last("LIMIT " + (size + 1));

        List<CouponTaskFail> rows = failMapper.selectList(wrapper);
        boolean hasMore = rows.size() > size;
        if (hasMore) rows = rows.subList(0, size);
        String next = null;
        if (hasMore && !rows.isEmpty()) {
            CouponTaskFail last = rows.get(rows.size() - 1);
            next = new CouponTaskFailCursor(last.getRowNo(), last.getId()).encode();
        }
        return new CursorPageResult<>(rows.stream().map(this::toFailView).toList(),
                total, size, hasMore, next);
    }

    private LambdaQueryWrapper<CouponTaskFail> failWrapper(Long taskId, Integer status) {
        return new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(status != null, CouponTaskFail::getStatus, status)
                // 待处理 tab 只看用户级失败；格式错误行（user_id 为空）在「全部」里看
                .isNotNull(status != null && status == CouponTaskFail.OPEN, CouponTaskFail::getUserId);
    }

    private AdminCouponTaskFailView toFailView(CouponTaskFail fail) {
        return new AdminCouponTaskFailView(
                fail.getRowNo(),
                fail.getUserId() == null ? null : String.valueOf(fail.getUserId()),
                fail.getInputValue(),
                fail.getReasonCode(),
                fail.getReason(),
                fail.getAttemptCount(),
                fail.getStatus(),
                fail.getResolvedByTaskId() == null ? null : "CT" + fail.getResolvedByTaskId(),
                fail.getCreatedAt());
    }

    public CouponTask requireTask(Long taskId) {
        CouponTask task = taskId == null ? null : taskMapper.selectById(taskId);
        if (task == null) {
            throw new BizException(ResultCode.NOT_FOUND, "发券任务不存在");
        }
        return task;
    }

    /** 导出前取齐并校验上限；调用方负责写响应。 */
    public List<CouponTaskFail> allFailures(Long taskId, Integer status) {
        Integer target = normalizeFailStatus(status);
        List<CouponTaskFail> rows = failMapper.selectList(new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(target != null, CouponTaskFail::getStatus, target)
                .isNotNull(Objects.equals(target, CouponTaskFail.OPEN), CouponTaskFail::getUserId)
                .orderByAsc(CouponTaskFail::getRowNo)
                .orderByAsc(CouponTaskFail::getId)
                .last("LIMIT " + (MAX_EXPORT + 1)));
        if (rows.size() > MAX_EXPORT) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "导出失败名单超过 " + MAX_EXPORT + " 条，请缩小范围");
        }
        return rows;
    }

    private Map<Long, String> merchantNames(List<CouponTask> tasks) {
        List<Long> ids = tasks.stream().map(CouponTask::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> result = new HashMap<>(ids.size());
        for (Merchant merchant : merchantMapper.selectBatchIds(ids)) {
            result.put(merchant.getId(), StringUtils.hasText(merchant.getName())
                    ? merchant.getName() : "商家 #" + merchant.getId());
        }
        return result;
    }

    private Map<Long, String> templateTitles(List<CouponTask> tasks) {
        List<Long> ids = tasks.stream().map(CouponTask::getTemplateId)
                .filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> result = new HashMap<>(ids.size());
        for (CouponTemplate template : templateMapper.selectBatchIds(ids)) {
            result.put(template.getId(), StringUtils.hasText(template.getTitle())
                    ? template.getTitle() : "券 #" + template.getId());
        }
        return result;
    }

    private Map<Long, Long> openFailCounts(List<CouponTask> tasks) {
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

    private String merchantName(Long merchantId) {
        if (merchantId == null) return "商家 #-";
        Merchant merchant = merchantMapper.selectById(merchantId);
        return merchant == null || !StringUtils.hasText(merchant.getName())
                ? "商家 #" + merchantId : merchant.getName();
    }

    private String templateTitle(Long templateId) {
        if (templateId == null) return "券 #-";
        CouponTemplate template = templateMapper.selectById(templateId);
        return template == null || !StringUtils.hasText(template.getTitle())
                ? "券 #" + templateId : template.getTitle();
    }

    private static String normalizeKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) return null;
        String value = keyword.trim();
        if (value.length() > 64) {
            throw new BizException(ResultCode.PARAM_ERROR, "关键词过长");
        }
        return value;
    }

    private static void validateRange(LocalDateTime from, LocalDateTime to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ResultCode.PARAM_ERROR, "时间范围不正确");
        }
    }

    private static void validateTaskStatus(Integer status) {
        if (status != null && !FAILED_STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "任务状态不正确");
        }
    }

    private static Integer normalizeFailStatus(Integer status) {
        if (status != null && status != CouponTaskFail.OPEN && status != CouponTaskFail.RESOLVED) {
            throw new BizException(ResultCode.PARAM_ERROR, "失败状态不正确");
        }
        return status;
    }

    private static long number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value instanceof Number n ? n.longValue() : 0L;
    }
}
