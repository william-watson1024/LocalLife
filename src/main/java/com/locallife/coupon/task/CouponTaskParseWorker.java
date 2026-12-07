package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 上传后的 Excel 异步解析：统计有效/重复/非法行，非法行落失败表；
 * 解析完成后再把任务从 PARSING 推进到 PENDING，交给 MQ reader。
 * <p>
 * 由 {@link CouponTaskParseService} 提交到解析线程池执行；同一个 taskId 同时只允许一个线程解析。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponTaskParseWorker {

    private static final int INVALID_BATCH = 500;

    private final CouponTaskMapper taskMapper;
    private final CouponTaskFailMapper failMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskPublisher publisher;
    private final CouponTaskParseScanner scanner;

    private final Set<Long> parsing = ConcurrentHashMap.newKeySet();

    void parse(Long taskId) {
        if (!parsing.add(taskId)) {
            return;
        }
        try {
            parseTask(taskId);
        } catch (RuntimeException e) {
            log.error("[定向发券] 异步解析异常 taskId={}", taskId, e);
            fail(taskId, "Excel 解析异常：" + truncate(e.getMessage()));
        } finally {
            parsing.remove(taskId);
        }
    }

    /** 解析主流程：扫表 → 落统计 → 校验有效用户与库存 → 推进到 PENDING → 投执行消息。 */
    private void parseTask(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (!isParsing(task)) {
            return;
        }

        CouponTaskExcelService.ScanResult scan = scan(taskId, task);
        if (scan == null) {
            return;
        }
        if (!isParsing(taskMapper.selectById(taskId))) {
            return; // 解析期间被取消
        }

        recordInvalid(task, scan.invalidRowsList());
        int statsUpdated = taskMapper.updateParsingStats(taskId, scan.totalRows(),
                scan.validUsers(), scan.duplicateRows(), scan.invalidRows());
        if (statsUpdated == 0) {
            return; // 统计落库前被取消
        }
        if (rejectIfUnusable(taskId, task, scan)) {
            return;
        }

        int updated = taskMapper.finishParsing(taskId, scan.totalRows(),
                scan.validUsers(), scan.duplicateRows(), scan.invalidRows());
        if (updated == 0) {
            log.info("[定向发券] 解析完成但任务已不是 PARSING taskId={}", taskId);
            return;
        }

        publishParsed(taskId);
        log.info("[定向发券] Excel 解析完成 taskId={} rows={} valid={} duplicate={} invalid={}",
                taskId, scan.totalRows(), scan.validUsers(), scan.duplicateRows(), scan.invalidRows());
    }

    /** 扫描失败要把任务落 FAILED，并把可读原因写进任务；返回 null 表示不需要继续。 */
    private CouponTaskExcelService.ScanResult scan(Long taskId, CouponTask task) {
        try {
            return scanner.scan(task);
        } catch (RuntimeException e) {
            log.warn("[定向发券] Excel 解析失败 taskId={}", taskId, e);
            fail(taskId, "Excel 解析失败：" + truncate(e.getMessage()));
            return null;
        }
    }

    /** 没有有效用户或库存不足：任务直接失败，不进入执行队列。 */
    private boolean rejectIfUnusable(Long taskId, CouponTask task,
                                     CouponTaskExcelService.ScanResult scan) {
        if (scan.validUsers() == 0) {
            fail(taskId, "请至少提交一个有效用户 ID");
            return true;
        }
        Integer remaining = templateMapper.remainingCount(task.getTemplateId());
        if (remaining == null || remaining < scan.validUsers()) {
            fail(taskId, "库存不足，当前剩余 "
                    + (remaining == null ? 0 : remaining) + " 张");
            return true;
        }
        return false;
    }

    /** 任务已经是 PENDING；投递失败只记日志，恢复 job 会补投。 */
    private void publishParsed(Long taskId) {
        CouponTask parsed = taskMapper.selectById(taskId);
        if (parsed == null) {
            return;
        }
        try {
            publisher.publishExecute(parsed);
        } catch (RuntimeException e) {
            log.warn("[定向发券] 解析完成但执行消息投递失败 taskId={}", taskId, e);
        }
    }

    private static boolean isParsing(CouponTask task) {
        return task != null && task.getStatus() != null && task.getStatus() == CouponTask.PARSING;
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
