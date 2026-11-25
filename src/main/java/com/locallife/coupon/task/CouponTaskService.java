package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.List;

/** 定向发券任务的创建、查询、取消；执行逻辑在 V1/V2 消费者里。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskParseService parseService;
    private final CouponTaskProperties properties;
    private final CouponTaskProgressService progressService;
    private final CouponTaskCancelService cancelService;

    public CouponTask create(Long merchantId, Long staffId, Long templateId, String title,
                             LocalDateTime scheduledAt, MultipartFile file) {
        if (!properties.isEnabled()) {
            throw new BizException(ResultCode.BIZ_ERROR, "定向发券暂未开放");
        }
        CouponTemplate tpl = requireOwnedTargetTemplate(merchantId, templateId);
        if (taskMapper.countActiveByTemplate(templateId) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请上传 Excel 文件");
        }
        if (file.getSize() > properties.getFileMaxBytes()) {
            throw new BizException(ResultCode.PARAM_ERROR, "文件不能超过 10 MB");
        }
        String original = file.getOriginalFilename();
        if (original == null || !original.toLowerCase().endsWith(".xlsx")) {
            throw new BizException(ResultCode.PARAM_ERROR, "请上传包含 userId 列的 .xlsx 文件");
        }

        long taskId = IdWorker.getId();
        Path target = storageDir().resolve(taskId + ".xlsx");
        try {
            Files.createDirectories(target.getParent());
            file.transferTo(target);
        } catch (IOException | IllegalStateException e) {
            log.warn("[定向发券] 保存 Excel 失败 taskId={}", taskId, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "文件保存失败");
        }

        CouponTask task = new CouponTask();
        task.setId(taskId);
        task.setTaskNo("CT" + taskId);
        task.setRootTaskId(taskId);
        task.setMerchantId(merchantId);
        task.setTemplateId(templateId);
        task.setTitle(StringUtils.hasText(title) ? title.trim() : tpl.getTitle() + " 定向发券");
        if (task.getTitle().length() > 64) {
            deleteQuietly(target);
            throw new BizException(ResultCode.PARAM_ERROR, "任务名称过长");
        }
        task.setSourceType("EXCEL");
        task.setSourceFile(taskId + ".xlsx");
        task.setSourceTotalRows(0);
        task.setStartRow(1);
        task.setStatus(CouponTask.PARSING);
        task.setTotalCount(0);
        task.setTemplateIssuedBefore(tpl.getIssuedCount() == null ? 0 : tpl.getIssuedCount());
        task.setSuccessCount(0);
        task.setFailedCount(0);
        task.setDuplicateRows(0);
        task.setInvalidRows(0);
        task.setReadRow(0);
        task.setScheduledAt(scheduledAt != null && scheduledAt.isAfter(LocalDateTime.now())
                ? scheduledAt : null);
        task.setCreatedBy(staffId);

        try {
            taskMapper.insert(task);
        } catch (RuntimeException e) {
            deleteQuietly(target);
            throw e;
        }

        boolean submitted;
        try {
            submitted = parseService.submit(taskId);
        } catch (RuntimeException e) {
            log.warn("[定向发券] 提交解析失败 taskId={}", taskId, e);
            submitted = false;
        }
        if (!submitted) {
            taskMapper.failParsing(taskId, "解析任务繁忙，请稍后重试");
            deleteQuietly(target);
            throw new BizException(ResultCode.SYSTEM_ERROR, "系统繁忙，请稍后重试");
        }
        log.info("[定向发券] 创建任务并提交解析 taskId={} merchantId={} templateId={}",
                taskId, merchantId, templateId);
        return task;
    }

    public PageResult<CouponTask> list(Long merchantId, Integer status, PageQuery query) {
        return PageResult.of(taskMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTask>()
                        .eq(CouponTask::getMerchantId, merchantId)
                        .eq(status != null, CouponTask::getStatus, status)
                        .orderByDesc(CouponTask::getCreatedAt)
                        .orderByDesc(CouponTask::getId)));
    }

    public CouponTask detail(Long merchantId, Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || !merchantId.equals(task.getMerchantId())) {
            throw new BizException(ResultCode.NOT_FOUND, "发券任务不存在");
        }
        return task;
    }

    public PageResult<CouponTaskFail> failures(Long merchantId, Long taskId, Integer status,
                                               PageQuery query) {
        detail(merchantId, taskId);
        validateFailStatus(status);
        return PageResult.of(failMapper.selectPage(query.toPage(),
                failWrapper(taskId, status)
                        .orderByAsc(CouponTaskFail::getRowNo)
                        .orderByAsc(CouponTaskFail::getId)));
    }

    /**
     * 游标分页：按 (row_no,id) 做 keyset，首页 COUNT，后续页不再 COUNT。
     * total 为 null 表示不是首页。
     */
    public CursorPageResult<CouponTaskFail> failuresCursor(Long merchantId, Long taskId,
                                                           Integer status, String cursor,
                                                           PageQuery query) {
        detail(merchantId, taskId);
        validateFailStatus(status);
        CouponTaskFailCursor after = CouponTaskFailCursor.decode(cursor);
        int size = query.sizeNo();

        Long total = after == null ? failMapper.selectCount(failWrapper(taskId, status)) : null;

        LambdaQueryWrapper<CouponTaskFail> wrapper = failWrapper(taskId, status);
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
        return new CursorPageResult<>(rows, total, size, hasMore, next);
    }

    public List<CouponTaskFail> allFailures(Long merchantId, Long taskId, Integer status) {
        detail(merchantId, taskId);
        validateFailStatus(status);
        return failMapper.selectList(failWrapper(taskId, status)
                .orderByAsc(CouponTaskFail::getRowNo)
                .orderByAsc(CouponTaskFail::getId));
    }

    private LambdaQueryWrapper<CouponTaskFail> failWrapper(Long taskId, Integer status) {
        return new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(status != null, CouponTaskFail::getStatus, status)
                // 待处理只看用户级失败；格式错误行（user_id 为空）在「全部」里看
                .isNotNull(status != null && status == CouponTaskFail.OPEN,
                        CouponTaskFail::getUserId);
    }

    private static void validateFailStatus(Integer status) {
        if (status != null && status != CouponTaskFail.OPEN && status != CouponTaskFail.RESOLVED) {
            throw new BizException(ResultCode.PARAM_ERROR, "失败状态不正确");
        }
    }

    public CouponTask cancel(Long merchantId, Long taskId) {
        CouponTask task = detail(merchantId, taskId);
        if (task.getStatus() != null && task.getStatus() == CouponTask.CANCELLED) return task;
        if (!task.canCancel()) {
            throw new BizException(ResultCode.BIZ_ERROR, "当前状态不能取消");
        }
        int affected = taskMapper.update(null, new LambdaUpdateWrapper<CouponTask>()
                .eq(CouponTask::getId, taskId)
                .eq(CouponTask::getMerchantId, merchantId)
                .in(CouponTask::getStatus, CouponTask.PENDING, CouponTask.RUNNING, CouponTask.PARSING)
                .set(CouponTask::getStatus, CouponTask.CANCELLED)
                .set(CouponTask::getFinishedAt, LocalDateTime.now()));
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "任务状态已变化，请刷新");
        }
        progressService.markCancelled(taskId);
        cancelService.releaseOpenBatches(taskId);
        return taskMapper.selectById(taskId);
    }

    public Path pathOf(CouponTask task) {
        return storageDir().resolve(task.getSourceFile());
    }

    public Path storageDir() {
        return Paths.get(properties.getStorageDir()).toAbsolutePath().normalize();
    }

    public boolean isV1() {
        return "v1".equalsIgnoreCase(properties.getEngine());
    }

    public Integer remainingCount(Long templateId) {
        return templateMapper.remainingCount(templateId);
    }

    public CouponTemplate requireOwnedTargetTemplate(Long merchantId, Long templateId) {
        CouponTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null || !merchantId.equals(tpl.getMerchantId())) {
            throw new BizException(ResultCode.NOT_FOUND, "优惠券不存在");
        }
        if (tpl.getStatus() == null || tpl.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券当前不可发放");
        }
        if (!Integer.valueOf(3).equals(tpl.getSaleMode())) {
            throw new BizException(ResultCode.BIZ_ERROR, "只有定向券可以创建发券任务");
        }
        return tpl;
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 删不掉就留给清理任务
        }
    }
}
