package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 上传后的 Excel 异步解析：统计有效/重复/非法行，非法行落失败表；
 * 解析完成后再把任务从 PARSING 推进到 PENDING，交给 MQ reader。
 */
@Slf4j
@Service
public class CouponTaskParseService {

    private static final int INVALID_BATCH = 500;

    private final CouponTaskMapper taskMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskExcelService excelService;
    private final CouponTaskPublisher publisher;
    private final CouponTaskProperties properties;
    private final TaskExecutor executor;
    private final Set<Long> parsing = ConcurrentHashMap.newKeySet();

    public CouponTaskParseService(CouponTaskMapper taskMapper,
                                  CouponTaskFailMapper failMapper,
                                  CouponTemplateMapper templateMapper,
                                  CouponTaskExcelService excelService,
                                  CouponTaskPublisher publisher,
                                  CouponTaskProperties properties,
                                  @Qualifier("couponTaskParseExecutor") TaskExecutor executor) {
        this.taskMapper = taskMapper;
        this.failMapper = failMapper;
        this.templateMapper = templateMapper;
        this.excelService = excelService;
        this.publisher = publisher;
        this.properties = properties;
        this.executor = executor;
    }

    /** @return false 线程池队列已满 */
    public boolean submit(Long taskId) {
        try {
            executor.execute(() -> parse(taskId));
            return true;
        } catch (TaskRejectedException e) {
            log.warn("[定向发券] Excel 解析队列已满 taskId={}", taskId);
            return false;
        }
    }

    private void parse(Long taskId) {
        if (!parsing.add(taskId)) {
            return;
        }
        try {
            CouponTask task = taskMapper.selectById(taskId);
            if (task == null || task.getStatus() == null || task.getStatus() != CouponTask.PARSING) {
                return;
            }

            Path file = Paths.get(properties.getStorageDir()).toAbsolutePath().normalize()
                    .resolve(task.getSourceFile());
            int maxRows = "v1".equalsIgnoreCase(properties.getEngine())
                    ? properties.getV1MaxUsers() : properties.getMaxUsers();

            CouponTaskExcelService.ScanResult scan;
            try {
                scan = excelService.scan(file, maxRows);
            } catch (RuntimeException e) {
                log.warn("[定向发券] Excel 解析失败 taskId={}", taskId, e);
                fail(taskId, "Excel 解析失败：" + truncate(e.getMessage()));
                return;
            }

            CouponTask latest = taskMapper.selectById(taskId);
            if (latest == null || latest.getStatus() == null
                    || latest.getStatus() != CouponTask.PARSING) {
                return; // 解析期间被取消
            }

            recordInvalid(task, scan.invalidRowsList());
            int statsUpdated = taskMapper.updateParsingStats(taskId, scan.totalRows(),
                    scan.validUsers(), scan.duplicateRows(), scan.invalidRows());
            if (statsUpdated == 0) {
                return; // 统计落库前被取消
            }

            if (scan.validUsers() == 0) {
                fail(taskId, "请至少提交一个有效用户 ID");
                return;
            }
            Integer remaining = templateMapper.remainingCount(task.getTemplateId());
            if (remaining == null || remaining < scan.validUsers()) {
                fail(taskId, "库存不足，当前剩余 "
                        + (remaining == null ? 0 : remaining) + " 张");
                return;
            }

            int updated = taskMapper.finishParsing(taskId, scan.totalRows(),
                    scan.validUsers(), scan.duplicateRows(), scan.invalidRows());
            if (updated == 0) {
                log.info("[定向发券] 解析完成但任务已不是 PARSING taskId={}", taskId);
                return;
            }

            CouponTask parsed = taskMapper.selectById(taskId);
            if (parsed != null) {
                try {
                    publisher.publishExecute(parsed);
                } catch (RuntimeException e) {
                    // 任务已经是 PENDING，恢复 job 会补投
                    log.warn("[定向发券] 解析完成但执行消息投递失败 taskId={}", taskId, e);
                }
            }
            log.info("[定向发券] Excel 解析完成 taskId={} rows={} valid={} duplicate={} invalid={}",
                    taskId, scan.totalRows(), scan.validUsers(), scan.duplicateRows(), scan.invalidRows());
        } catch (RuntimeException e) {
            log.error("[定向发券] 异步解析异常 taskId={}", taskId, e);
            fail(taskId, "Excel 解析异常：" + truncate(e.getMessage()));
        } finally {
            parsing.remove(taskId);
        }
    }

    private void recordInvalid(CouponTask task, List<CouponTaskExcelService.InvalidRow> invalidRows) {
        failMapper.deleteInvalid(task.getId());
        if (invalidRows == null || invalidRows.isEmpty()) return;

        List<CouponTaskFail> rows = new ArrayList<>(Math.min(invalidRows.size(), INVALID_BATCH));
        for (CouponTaskExcelService.InvalidRow row : invalidRows) {
            CouponTaskFail fail = new CouponTaskFail();
            fail.setId(IdWorker.getId());
            fail.setTaskId(task.getId());
            fail.setRootTaskId(task.getRootTaskId());
            fail.setMerchantId(task.getMerchantId());
            fail.setBatchNo(null);
            fail.setUserId(null);
            fail.setRowNo(row.rowNo());
            fail.setInputValue(truncateValue(row.value()));
            fail.setReasonCode(CouponTaskFail.INVALID_USER_ID);
            fail.setReason("用户 ID 格式错误");
            fail.setAttemptCount(1);
            fail.setStatus(CouponTaskFail.OPEN);
            rows.add(fail);
            if (rows.size() >= INVALID_BATCH) {
                failMapper.insertBatch(rows);
                rows = new ArrayList<>(INVALID_BATCH);
            }
        }
        if (!rows.isEmpty()) {
            failMapper.insertBatch(rows);
        }
    }

    private void fail(Long taskId, String message) {
        if (taskMapper.failParsing(taskId, truncate(message)) > 0) {
            log.warn("[定向发券] Excel 解析失败 taskId={} reason={}", taskId, message);
        }
    }

    private static String truncate(String message) {
        if (message == null) return "未知错误";
        return message.length() > 240 ? message.substring(0, 240) : message;
    }

    private static String truncateValue(String value) {
        if (value == null) return null;
        return value.length() > 120 ? value.substring(0, 120) : value;
    }
}
