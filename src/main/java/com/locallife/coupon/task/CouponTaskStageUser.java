package com.locallife.coupon.task;

/**
 * V2 分发阶段暂存的一条用户记录：Excel 行号 + userId。
 * <p>
 * Redis 批次里存的是 {@code "rowNo:userId"} 字符串，分发时先还原成这个强类型，
 * 后续筛选、写券、写失败明细都用它，避免在业务代码里反复拆字符串。
 */
record CouponTaskStageUser(int rowNo, long userId) {
}
