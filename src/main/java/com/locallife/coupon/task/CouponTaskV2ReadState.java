package com.locallife.coupon.task;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * V2 读取阶段的游标与缓冲：断点、去重集合、当前批缓冲与最后处理行。
 * <p>
 * 只在一次 execute 内使用；批大小随读取配置一起传入，读取循环与暂存协作者共享这一份状态。
 */
final class CouponTaskV2ReadState {

    final int startRow;
    final int checkpoint;
    final int batchSize;
    final List<CouponTaskExcelService.Row> buffer;
    final Set<Long> seen = new HashSet<>();
    int lastRow;

    CouponTaskV2ReadState(CouponTask task, int batchSize) {
        this.checkpoint = task.getReadRow() == null ? 0 : task.getReadRow();
        this.startRow = task.getStartRow() == null ? 1 : task.getStartRow();
        this.batchSize = batchSize;
        this.buffer = new ArrayList<>(batchSize);
        this.lastRow = checkpoint;
    }
}
