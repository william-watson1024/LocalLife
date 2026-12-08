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

    /** 由原任务派生一个新任务的入参；retryMode/suffix 决定这次是哪种续传。 */
    private record ResumeSpec(
            CouponTask parent,
            Long merchantId,
            Long staffId,
            int startRow,
            String retryMode,
            String suffix,
            Integer resumeFromBatch,
            Long createdBy) {}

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
        return createFromRow(new ResumeSpec(parent, merchantId, staffId, nextRow,
                CouponTask.RETRY_CONTINUE, "继续发放", null, staffId));
    }

    public CouponTask retryFailed(Long merchantId, Long staffId, Long parentId) {
        CouponTask parent = taskService.detail(merchantId, parentId);
        if (taskService.isV1()) {
            throw new BizException(ResultCode.BIZ_ERROR, "V1 不支持失败重试");
        }
        int maxRows = properties.getMaxUsers();
        List<CouponTaskFail> fails = failMapper.selectList(new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, parentId)
                .eq(CouponTaskFail::getStatus, CouponTaskFail.OPEN)
                .isNotNull(CouponTaskFail::getUserId)
                .orderByAsc(CouponTaskFail::getId)
                .last("LIMIT " + (maxRows + 1)));
        if (fails.size() > maxRows) {
            // 宁可拒绝也不静默丢弃：超出部分仍是 OPEN，运营需要分批重试
            throw new BizException(ResultCode.BIZ_ERROR,
                    "失败用户过多，单次最多重试 " + maxRows + " 条，请分批重试");
        }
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
        if (parent.getStatus() == null || parent.getStatus() != CouponTask.INTERRUPTED) {
            // 与“继续发放”同一口径：只有已中断的任务才允许定点续传
            throw new BizException(ResultCode.BIZ_ERROR, "当前状态不能定点续传");
        }
        int row = resolveResumeRow(parent, fromBatch, fromRow);
        return createFromRow(new ResumeSpec(parent, parent.getMerchantId(), null, row,
                CouponTask.RETRY_RESUME, "定点续传", fromBatch, adminUserId));
    }

    /**
     * 定点续传的起点：优先按批次，其次按指定行，都没给就沿用原任务断点。
     * 行号从 1 开始，0/负数视为“没指定”。
     */
    private int resolveResumeRow(CouponTask parent, Integer fromBatch, Integer fromRow) {
        int row = 0;
        if (fromBatch != null) {
            CouponTaskBatch batch = batchMapper.selectByTaskBatch(parent.getId(), fromBatch);
            if (batch == null) throw new BizException(ResultCode.BIZ_ERROR, "批次不存在");
            row = batch.getFromRow() == null ? 0 : batch.getFromRow();
        } else if (fromRow != null) {
            row = fromRow;
        }
        if (row <= 0) {
            row = Math.max(parent.getReadRow() == null ? 0 : parent.getReadRow(),
                    (parent.getStartRow() == null ? 1 : parent.getStartRow()) - 1) + 1;
        }
        return row;
    }

    private CouponTask createFromRow(ResumeSpec spec) {
        if (spec.startRow() < 1) throw new BizException(ResultCode.PARAM_ERROR, "续传行号必须从 1 开始");
        CouponTemplate tpl = taskService.requireOwnedTargetTemplate(spec.merchantId(),
                spec.parent().getTemplateId());
        CouponTaskExcelService.ScanResult scan = excelService.scanFrom(
                taskService.pathOf(spec.parent()), spec.startRow(), scanMaxUsers());
        if (scan.validUsers() == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该位置之后没有可发放的用户");
        }
        requireStock(tpl, scan.validUsers());

        CouponTask child = baseChild(spec.parent(), IdWorker.getId(), scan.validUsers(), spec.startRow());
        child.setSourceType(spec.parent().getSourceType());
        child.setSourceFile(spec.parent().getSourceFile());
        child.setSourceTotalRows(spec.parent().getSourceTotalRows());
        child.setDuplicateRows(scan.duplicateRows());
        child.setInvalidRows(scan.invalidRows());
        child.setRetryMode(spec.retryMode());
        child.setResumeFromRow(spec.startRow());
        child.setResumeFromBatch(spec.resumeFromBatch());
        child.setTitle(trimTitle(spec.parent().getTitle() + " " + spec.suffix()));
        // 创建人、续传批次在 insert 前就确定，避免 insert 后再 update 造成非原子状态
        child.setCreatedBy(spec.createdBy());
        insertAndPublish(child, null);
        return child;
    }

    /** 续传/重试阶段允许扫描的行数上限；V1 还有更小的硬上限。 */
    private int scanMaxUsers() {
        return Math.min(properties.getMaxUsers(),
                taskService.isV1() ? properties.getV1MaxUsers() : properties.getMaxUsers());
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
