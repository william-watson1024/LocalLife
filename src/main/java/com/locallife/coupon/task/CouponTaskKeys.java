package com.locallife.coupon.task;

/** 定向发券在 Redis 里的 key 命名；批次按 taskId + batchNo 隔离。 */
final class CouponTaskKeys {

    private CouponTaskKeys() {
    }

    static String progress(Long taskId) {
        return "coupon:task:" + taskId + ":progress";
    }

    static String batch(Long taskId, int batchNo) {
        return "coupon:task:" + taskId + ":batch:" + batchNo;
    }

    static String readerLock(Long taskId) {
        return "coupon:task:" + taskId + ":reader-lock";
    }

    static String cancel(Long taskId) {
        return "coupon:task:" + taskId + ":cancel";
    }

    static String parseLock(Long taskId) {
        return "coupon:task:" + taskId + ":parse-lock";
    }
}
