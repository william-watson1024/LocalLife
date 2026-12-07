package com.locallife.coupon.support;

/**
 * 定向发券收尾的商户通知端口。
 * <p>
 * coupon 只负责发券与任务终态，不直接依赖 merchant 的通知实现；实现由 merchant 提供。
 * 通知是旁路：实现内部吞异常只记日志，不能影响发券结果。
 */
public interface MerchantNotificationPort {

    void notifyCouponTaskFailed(Long merchantId, Long taskId, String taskTitle,
                                int successCount, int failedCount);

    void notifyCouponTaskDone(Long merchantId, CouponTaskDoneNotice notice);

    /** 定向发券收尾通知的内容（全部成功 / 部分成功）。 */
    record CouponTaskDoneNotice(
            Long taskId,
            String taskTitle,
            boolean partial,
            int successCount,
            int failedCount) {}
}
