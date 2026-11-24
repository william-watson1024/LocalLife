package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 重试/继续发放/运营定点续传：都新建任务，共享原任务的 rootTaskId。
 * 商家侧「继续发放」的起点由系统算，不允许改行号；运营定点续传才允许指定。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskFollowUpService {

    private final CouponTaskMapper taskMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTaskBatchMapper batchMapper;
    private final CouponTaskService taskService;
    private final CouponTaskExcelService excelService;
    private final CouponTaskPublisher publisher;
    private final CouponTaskProperties properties;

    public CouponTask continueTask(Long merchantId, Long staffId, Long parentId) {
        CouponTask parent = taskService.detail(merchantId, parentId);
        if (parent.getStatus() == null || parent.getStatus() != CouponTask.INTERRUPTED) {
            throw new BizException(ResultCode.BIZ_ERROR, "只有已中断的任务可以继续发放");
        }
        int startRow = parent.getStartRow() == null ? 1 : parent.getStartRow();
        int nextRow = Math.max(parent.getReadRow() == null ? 0 : parent.getReadRow(),
                startRow - 1) + 1;
        // 兜底：即使 read_row 因异常没回退，也从最早未完成批次重读。
        Integer earliest = batchMapper.minUnfinishedFromRow(parentId);
        if (earliest != null) {
            nextRow = Math.max(startRow, Math.min(nextRow, earliest));
        }
        return createFromRow(merchantId, staffId, parent, nextRow, CouponTask.RETRY_CONTINUE,
                "继续发放", false);
    }

    public CouponTask retryFailed(Long merchantId, Long staffId, Long parentId) {
        CouponTask parent = taskService.detail(merchantId, parentId);
        if (taskService.isV1()) {
            throw new BizException(ResultCode.BIZ_ERROR, "V1 不支持失败重试");
        }
        List<CouponTaskFail> fails = failMapper.selectList(new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, parentId)
                .eq(CouponTaskFail::getStatus, CouponTaskFail.OPEN)
                .isNotNull(CouponTaskFail::getUserId)
                .orderByAsc(CouponTaskFail::getId)
                .last("LIMIT " + properties.getMaxUsers()));
        if (fails.isEmpty()) {
            throw new BizException(ResultCode.BIZ_ERROR, "没有可重试的失败用户");
        }
        List<Long> userIds = fails.stream().map(CouponTaskFail::getUserId).distinct().toList();
        CouponTemplate tpl = taskService.requireOwnedTargetTemplate(merchantId, parent.getTemplateId());
        requireStock(tpl, userIds.size());

        long taskId = IdWorker.getId();
        Path file = taskService.storageDir().resolve(taskId + ".xlsx");
        try {
            Files.createDirectories(file.getParent());
            excelService.writeUserIds(file, userIds);
        } catch (IOException e) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "生成重试名单失败");
        }

        CouponTask child = baseChild(parent, taskId, userIds.size(), 1);
        child.setSourceType("FAIL_LIST");
        child.setSourceFile(taskId + ".xlsx");
        child.setSourceTotalRows(userIds.size());
        child.setRetryMode(CouponTask.RETRY_FAILED);
        child.setTitle(trimTitle(parent.getTitle() + " 失败重试"));
        child.setCreatedBy(staffId);
        insertAndPublish(child, file);
        return child;
    }

    /** 平台运营定点续传：允许指定行/批，商家侧不暴露。 */
    public CouponTask adminResume(Long parentId, Integer fromRow, Integer fromBatch, Long adminUserId) {
        CouponTask parent = taskMapper.selectById(parentId);
        if (parent == null) throw new BizException(ResultCode.NOT_FOUND, "发券任务不存在");
        if (parent.getStatus() == null || parent.getStatus() == CouponTask.SUCCESS
                || parent.getStatus() == CouponTask.RUNNING) {
            throw new BizException(ResultCode.BIZ_ERROR, "当前状态不能定点续传");
        }
        int row = 0;
        if (fromBatch != null) {
            CouponTaskBatch batch = batchMapper.selectByTaskBatch(parentId, fromBatch);
            if (batch == null) throw new BizException(ResultCode.BIZ_ERROR, "批次不存在");
            row = batch.getFromRow() == null ? 0 : batch.getFromRow();
        } else if (fromRow != null) {
            row = fromRow;
        }
        if (row <= 0) {
            row = Math.max(parent.getReadRow() == null ? 0 : parent.getReadRow(),
                    (parent.getStartRow() == null ? 1 : parent.getStartRow()) - 1) + 1;
        }
        CouponTask child = createFromRow(parent.getMerchantId(), null, parent, row,
                CouponTask.RETRY_RESUME, "定点续传", true);
        child.setResumeFromBatch(fromBatch);
        child.setCreatedBy(adminUserId);
        taskMapper.updateById(child);
        return child;
    }

    private CouponTask createFromRow(Long merchantId, Long staffId, CouponTask parent,
                                     int startRow, String retryMode, String suffix, boolean admin) {
        if (startRow < 1) throw new BizException(ResultCode.PARAM_ERROR, "续传行号必须从 1 开始");
        CouponTemplate tpl = taskService.requireOwnedTargetTemplate(merchantId, parent.getTemplateId());
        CouponTaskExcelService.ScanResult scan = excelService.scanFrom(
                taskService.pathOf(parent), startRow,
                Math.min(properties.getMaxUsers(), taskService.isV1() ? properties.getV1MaxUsers() : properties.getMaxUsers()));
        if (scan.validUsers() == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该位置之后没有可发放的用户");
        }
        requireStock(tpl, scan.validUsers());

        CouponTask child = baseChild(parent, IdWorker.getId(), scan.validUsers(), startRow);
        child.setSourceType(parent.getSourceType());
        child.setSourceFile(parent.getSourceFile());
        child.setSourceTotalRows(parent.getSourceTotalRows());
        child.setDuplicateRows(scan.duplicateRows());
        child.setInvalidRows(scan.invalidRows());
        child.setRetryMode(retryMode);
        child.setResumeFromRow(startRow);
        child.setTitle(trimTitle(parent.getTitle() + " " + suffix));
        if (!admin) child.setCreatedBy(staffId);
        insertAndPublish(child, null);
        return child;
    }

    private CouponTask baseChild(CouponTask parent, long id, int total, int startRow) {
        CouponTask child = new CouponTask();
        child.setId(id);
        child.setTaskNo("CT" + id);
        child.setRootTaskId(parent.getRootTaskId());
        child.setParentTaskId(parent.getId());
        child.setMerchantId(parent.getMerchantId());
        child.setTemplateId(parent.getTemplateId());
        child.setTitle(trimTitle(parent.getTitle() + " 继续"));
        child.setSourceFile(parent.getSourceFile());
        child.setSourceTotalRows(parent.getSourceTotalRows());
        child.setStartRow(startRow);
        child.setReadRow(Math.max(0, startRow - 1));
        child.setStatus(CouponTask.PENDING);
        child.setTotalCount(total);
        child.setTemplateIssuedBefore(parent.getTemplateIssuedBefore() == null
                ? 0 : parent.getTemplateIssuedBefore());
        child.setSuccessCount(0);
        child.setFailedCount(0);
        child.setDuplicateRows(0);
        child.setInvalidRows(0);
        child.setCreatedAt(LocalDateTime.now());
        return child;
    }

    private void insertAndPublish(CouponTask child, Path cleanupOnFailure) {
        try {
            if (taskMapper.countActiveByTemplate(child.getTemplateId()) > 0) {
                throw new BizException(ResultCode.BIZ_ERROR, "该券有执行中的任务，请等待完成");
            }
            taskMapper.insert(child);
            publisher.publishExecute(child);
        } catch (RuntimeException e) {
            if (cleanupOnFailure != null) {
                try {
                    Files.deleteIfExists(cleanupOnFailure);
                } catch (IOException ignored) {
                    // 留给清理任务
                }
            }
            throw e;
        }
    }

    private void requireStock(CouponTemplate tpl, int users) {
        // 单独查模板余量，避免把“库存不足”留到执行阶段才发现
        Integer left = taskService.remainingCount(tpl.getId());
        if (left == null || left < users) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "库存不足，当前剩余 " + (left == null ? 0 : left) + " 张");
        }
    }

    private static String trimTitle(String title) {
        return title.length() > 64 ? title.substring(0, 64) : title;
    }
}
