package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;

/**
 * 失败明细行的统一构造：字段集合、初始状态 {@code OPEN}、尝试次数 1 都在这里定。
 * <p>
 * 会写失败明细的路径有三处（批量写券回退单条、读取阶段扣库存、分发阶段资格判定），
 * 它们只差原因与 userId/rowNo 的来源，行本身的字段必须完全一致。
 */
final class CouponTaskFails {

    private CouponTaskFails() {}

    static CouponTaskFail open(CouponTask task, int batchNo, long userId, int rowNo,
                               CouponTaskFailReason reason) {
        CouponTaskFail fail = new CouponTaskFail();
        fail.setId(IdWorker.getId());
        fail.setTaskId(task.getId());
        fail.setRootTaskId(task.getRootTaskId());
        fail.setMerchantId(task.getMerchantId());
        fail.setBatchNo(batchNo);
        fail.setUserId(userId);
        fail.setRowNo(rowNo);
        fail.setInputValue(String.valueOf(userId));
        fail.setReasonCode(reason.code());
        fail.setReason(reason.reason());
        fail.setAttemptCount(1);
        fail.setStatus(CouponTaskFail.OPEN);
        return fail;
    }
}
