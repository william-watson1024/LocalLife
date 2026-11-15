package com.locallife.payment.gateway;

/**
 * 退款结果。
 * <p>
 * {@code PROCESSING} 单独存在是必须的：渠道请求超时时，钱可能已经退出去了，
 * 只是我们没收到响应。这种情况只能进「退款中」，等下一轮去查，不能再发一次。
 */
public record RefundResult(Status status, String channelRefundNo, String message) {

    public enum Status { SUCCESS, PROCESSING, FAILED }

    public static RefundResult success(String channelRefundNo) {
        return new RefundResult(Status.SUCCESS, channelRefundNo, "ok");
    }

    public static RefundResult processing(String channelRefundNo, String message) {
        return new RefundResult(Status.PROCESSING, channelRefundNo, message);
    }

    public static RefundResult failed(String message) {
        return new RefundResult(Status.FAILED, null, message);
    }
}
