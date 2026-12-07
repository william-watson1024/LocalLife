package com.locallife.coupon.task;

/**
 * 读取阶段被取消：由 {@code CouponTaskV2ReaderService} 捕获后把任务落成 CANCELLED。
 * <p>
 * 用运行时异常跳出 EasyExcel 的读回调，避免在每一行都判断取消标记。
 */
final class CouponTaskV2ReaderCancelled extends RuntimeException {}
