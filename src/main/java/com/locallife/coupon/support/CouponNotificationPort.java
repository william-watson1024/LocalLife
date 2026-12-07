package com.locallife.coupon.support;

import java.util.List;

/**
 * 发券后的「券到账」站内通知端口。
 * <p>
 * coupon 只负责发券，不直接依赖 notification 的实现；实现由 notification 模块提供。
 * 通知是旁路：实现必须吞掉异常只记日志，不能影响已经成功的发券结果。
 */
public interface CouponNotificationPort {

    void pushReceived(Long userId, Long userCouponId, Long templateId, String couponTitle);

    void pushReceivedBatch(Long templateId, String couponTitle, List<Receipt> receipts);

    /** 一笔已发出的券：批量通知只需要这两个字段。 */
    record Receipt(Long userId, Long userCouponId) {}
}
