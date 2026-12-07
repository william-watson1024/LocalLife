package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

/**
 * 商家创建定向发券任务：入参校验、Excel 落盘、任务行组装与解析排队。
 * <p>
 * 只负责“把任务建出来”；任务的查询/文件定位仍在 {@link CouponTaskService}，
 * 执行逻辑在 V1/V2 消费者里。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskCreateService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskParseService parseService;
    private final CouponTaskProperties properties;
    private final CouponTaskService taskService;

    /** 创建任务的入参：商家/操作人、目标券、标题、预约时间、上传文件。 */
    public record CreateCommand(
            Long merchantId,
            Long staffId,
            Long templateId,
            String title,
            LocalDateTime scheduledAt,
            MultipartFile file) {}

    public CouponTask create(CreateCommand command) {
        if (!properties.isEnabled()) {
            throw new BizException(ResultCode.BIZ_ERROR, "定向发券暂未开放");
        }
        CouponTemplate tpl = taskService.requireOwnedTargetTemplate(command.merchantId(),
                command.templateId());
        if (taskMapper.countActiveByTemplate(command.templateId()) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成");
        }
        validateUpload(command.file());

        long taskId = IdWorker.getId();
        Path target = taskService.storageDir().resolve(taskId + ".xlsx");
        saveUpload(command.file(), target, taskId);

        CouponTask task = buildTask(command, tpl, taskId);
        if (task.getTitle().length() > 64) {
            deleteQuietly(target);
            throw new BizException(ResultCode.PARAM_ERROR, "任务名称过长");
        }
        try {
            taskMapper.insert(task);
        } catch (RuntimeException e) {
            deleteQuietly(target);
            throw e;
        }

        submitParse(taskId, target);
        log.info("[定向发券] 创建任务并提交解析 taskId={} merchantId={} templateId={}",
                taskId, command.merchantId(), command.templateId());
        return task;
    }

    /** 上传文件的三道校验：非空、大小、扩展名；顺序与旧接口的报错顺序一致。 */
    private void validateUpload(MultipartFile file) {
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
    }

    /** 落盘失败要带上 taskId 日志，并把 IO 异常统一转成业务错误码。 */
    private void saveUpload(MultipartFile file, Path target, long taskId) {
        try {
            Files.createDirectories(target.getParent());
            file.transferTo(target);
        } catch (IOException | IllegalStateException e) {
            log.warn("[定向发券] 保存 Excel 失败 taskId={}", taskId, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "文件保存失败");
        }
    }

    /** 只组装任务行，不落库；标题长度校验由调用方在落库前做。 */
    private CouponTask buildTask(CreateCommand command, CouponTemplate tpl, long taskId) {
        CouponTask task = new CouponTask();
        task.setId(taskId);
        task.setTaskNo("CT" + taskId);
        task.setRootTaskId(taskId);
        task.setMerchantId(command.merchantId());
        task.setTemplateId(command.templateId());
        task.setTitle(StringUtils.hasText(command.title())
                ? command.title().trim() : tpl.getTitle() + " 定向发券");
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
        task.setScheduledAt(command.scheduledAt() != null && command.scheduledAt().isAfter(LocalDateTime.now())
                ? command.scheduledAt() : null);
        task.setCreatedBy(command.staffId());
        return task;
    }

    /** 解析排队失败：任务已落库，回写失败态并清掉刚上传的文件，避免留下无法执行的任务。 */
    private void submitParse(long taskId, Path target) {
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
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 删不掉就留给清理任务
        }
    }
}
