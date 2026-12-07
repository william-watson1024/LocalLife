package com.locallife.payment.gateway;

import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.entity.PaymentRefund;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 假支付渠道。
 * <p>
 * 它存在的意义不是「省掉对接」，而是让支付与退款的逻辑（验签、幂等、状态分支、失败重试）
 * 在本地就能被真实执行一遍。接微信/支付宝时是新增一个 {@link PaymentGateway} 实现，
 * 这里一行都不用改。
 * <p>
 * 本类只做编排：验签交给 {@link MockGatewaySigner}，报文交给 {@link MockCallbackCodec}，
 * 账单交给 {@link MockBillSource}，退款台账交给 {@link MockRefundLedger}；
 * 渠道故障档位（{@link Mode}）仍在网关上，决定每次退款的返回分支。
 */
@Component
public class MockPaymentGateway implements PaymentGateway {

    public static final String CHANNEL = "MOCK";
    public static final String HEADER_TIMESTAMP = MockGatewaySigner.HEADER_TIMESTAMP;
    public static final String HEADER_SIGNATURE = MockGatewaySigner.HEADER_SIGNATURE;

    /** 退款的故障档位，只在测试和手工演练里切换 */
    public enum Mode {
        /** 正常：退款立刻成功 */
        OK,
        /** 渠道一直拒绝 */
        FAIL,
        /** 第一次超时（钱其实退出去了），查一次就能查到成功 */
        TIMEOUT_ONCE,
        /** 一直处理中：用来验证查询退避和「转人工」 */
        PROCESSING_ALWAYS
    }

    private final MockGatewaySigner signer;
    private final MockCallbackCodec codec;
    private final MockBillSource billSource;
    private final MockRefundLedger refundLedger;

    private volatile Mode mode = Mode.OK;

    public MockPaymentGateway(MockGatewaySigner signer,
                              MockCallbackCodec codec,
                              MockBillSource billSource,
                              MockRefundLedger refundLedger) {
        this.signer = signer;
        this.codec = codec;
        this.billSource = billSource;
        this.refundLedger = refundLedger;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public PrepayResult prepay(PaymentOrder order) {
        return new PrepayResult(CHANNEL, "/pay/" + order.orderNo(), order.payDeadline());
    }

    @Override
    public CallbackMessage parseAndVerify(String body, Map<String, String> headers) {
        signer.verify(body, headers);
        return codec.parse(body);
    }

    @Override
    public RefundResult refund(PaymentRefund refund) {
        refundLedger.recordCall(refund);
        if (mode == Mode.FAIL) {
            return RefundResult.failed("mock 渠道：退款失败");
        }
        if (mode == Mode.PROCESSING_ALWAYS) {
            // 钱其实退成功了，但渠道就是不给结论
            refundLedger.markRefunded(refund);
            return RefundResult.processing(channelRefundNo(refund), "mock 渠道：处理中");
        }
        boolean first = refundLedger.markRefunded(refund);
        if (mode == Mode.TIMEOUT_ONCE && first) {
            // 钱其实退出去了，但这次响应丢在路上
            return RefundResult.processing(channelRefundNo(refund), "mock 渠道：响应超时");
        }
        return RefundResult.success(channelRefundNo(refund));
    }

    @Override
    public RefundResult queryRefund(PaymentRefund refund) {
        if (mode == Mode.FAIL) {
            return RefundResult.failed("mock 渠道：退款失败");
        }
        if (mode == Mode.PROCESSING_ALWAYS) {
            return RefundResult.processing(channelRefundNo(refund), "mock 渠道：处理中");
        }
        return refundLedger.isRefunded(refund)
                ? RefundResult.success(channelRefundNo(refund))
                : RefundResult.failed("mock 渠道：查不到这笔退款");
    }

    @Override
    public List<BillRow> downloadBill(LocalDate date) {
        return billSource.downloadBill(CHANNEL, date);
    }

    /** 测试用：让账单下载失败，验证对账任务的失败分支 */
    public void setBillFailure(boolean failure) {
        billSource.setBillFailure(failure);
    }

    /**
     * 伪造一条已签名的回调，供收银台和测试使用。
     * <p>
     * 默认流水号按订单号固定生成：用户双击「确认支付」时两次是同一笔，
     * 会撞唯一键走幂等分支，而不是误产生一张退款单。
     */
    public SignedCallback buildCallback(PaymentOrder order) {
        return buildCallback(order, "MOCK-" + order.orderNo());
    }

    public SignedCallback buildCallback(PaymentOrder order, String channelTradeNo) {
        String body = codec.bodyFor(order, channelTradeNo);
        long timestamp = System.currentTimeMillis();
        return new SignedCallback(body, Map.of(
                HEADER_TIMESTAMP, String.valueOf(timestamp),
                HEADER_SIGNATURE, signer.sign(body, timestamp)));
    }

    /** 计算签名，测试里手改报文时也要用它重新签 */
    public String sign(String body, long timestamp) {
        return signer.sign(body, timestamp);
    }

    /** 切故障档位 + 清状态，只给测试和手工演练用 */
    public void resetRefundState(Mode next) {
        this.mode = next;
        this.refundLedger.clear();
    }

    /** 渠道一共被调用了几次「发起退款」，用于断言不会重复退 */
    public int refundCalls() {
        return refundLedger.refundCalls();
    }

    /** 某一个退款单被发起了几次，测试里用它排除别的数据的干扰 */
    public int refundCalls(Long refundId) {
        return refundLedger.refundCalls(refundId);
    }

    private String channelRefundNo(PaymentRefund refund) {
        return "MOCK-RF-" + refund.getId();
    }

    public record SignedCallback(String body, Map<String, String> headers) {
    }
}
