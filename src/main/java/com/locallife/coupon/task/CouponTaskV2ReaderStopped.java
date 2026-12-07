package com.locallife.coupon.task;

/**
 * 读取阶段发现任务已停止（中断/终态）：正常退出，不落终态、不重试。
 * <p>
 * 与 {@link CouponTaskV2ReaderCancelled} 分开，是为了让“已停止”和“用户取消”走不同的收尾。
 */
final class CouponTaskV2ReaderStopped extends RuntimeException {}
