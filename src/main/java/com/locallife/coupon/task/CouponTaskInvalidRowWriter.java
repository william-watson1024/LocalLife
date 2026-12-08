package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析阶段非法行的重写：先删上一轮旧行，再分批插入本轮新行。
 * <p>
 * 放在同一事务里，中途任何一批失败都会整体回滚，不会留下“旧行已删、新行只写了一半”的中间态。
 */
@Component
@RequiredArgsConstructor
public class CouponTaskInvalidRowWriter {

    private static final int INVALID_BATCH = 500;

    private final CouponTaskFailMapper failMapper;

    @Transactional
    public void rewrite(CouponTask task, List<CouponTaskExcelService.InvalidRow> invalidRows) {
        failMapper.deleteInvalid(task.getId());
        if (invalidRows == null || invalidRows.isEmpty()) {
            return;
        }

        List<CouponTaskFail> rows = new ArrayList<>(Math.min(invalidRows.size(), INVALID_BATCH));
        for (CouponTaskExcelService.InvalidRow row : invalidRows) {
            rows.add(toFail(task, row));
            if (rows.size() >= INVALID_BATCH) {
                failMapper.insertBatch(rows);
                rows = new ArrayList<>(INVALID_BATCH);
            }
        }
        if (!rows.isEmpty()) {
            failMapper.insertBatch(rows);
        }
    }

    private static CouponTaskFail toFail(CouponTask task, CouponTaskExcelService.InvalidRow row) {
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
        return fail;
    }

    private static String truncateValue(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 120 ? value.substring(0, 120) : value;
    }
}
