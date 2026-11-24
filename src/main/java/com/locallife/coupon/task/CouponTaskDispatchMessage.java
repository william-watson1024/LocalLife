package com.locallife.coupon.task;

/** V2 分发消息；batchNo 为空表示读取结束事件。 */
public record CouponTaskDispatchMessage(
        Long taskId,
        Integer batchNo,
        Integer count,
        Integer fromRow,
        Integer toRow) {

    public boolean end() {
        return batchNo == null;
    }

    public static CouponTaskDispatchMessage end(Long taskId) {
        return new CouponTaskDispatchMessage(taskId, null, null, null, null);
    }
}
