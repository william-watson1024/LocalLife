package com.locallife.order.service;

/**
 * 订单侧需要的商户通知端口：order 只负责业务事件，通知写入由 merchant 实现。
 * <p>
 * 通知是旁路：实现内部吞异常只记日志，不能影响核销主流程。
 */
public interface MerchantNotificationPort {

    void notifyVerifyConflict(Long merchantId, String orderNo);
}
