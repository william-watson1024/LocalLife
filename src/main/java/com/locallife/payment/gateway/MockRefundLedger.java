package com.locallife.payment.gateway;

import com.locallife.payment.entity.PaymentRefund;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Mock 渠道的退款台账：记录哪些退款单「真的退成功了」、每个退款单被发起/查询了几次。
 * <p>
 * 这是故障演练用的内存状态，不落库；切故障档位时由
 * {@link MockPaymentGateway#resetRefundState(MockPaymentGateway.Mode)} 清空。
 * 把计数与去重状态收在这里，网关只按渠道档位做分支。
 */
@Component
public class MockRefundLedger {

    /** 已经「真实退成功」的退款单，queryRefund 查的就是它 */
    private final Map<Long, Boolean> refunded = new ConcurrentHashMap<>();
    /** 按退款单统计「发起退款」被调用了几次，测试用它断言不会重复退 */
    private final Map<Long, AtomicInteger> callsById = new ConcurrentHashMap<>();
    private final AtomicInteger refundCalls = new AtomicInteger();

    /** 记一次「发起退款」调用。 */
    public void recordCall(PaymentRefund refund) {
        refundCalls.incrementAndGet();
        callsById.computeIfAbsent(refund.getId(), k -> new AtomicInteger()).incrementAndGet();
    }

    /**
     * 把退款单标记成已退成功。
     *
     * @return true 表示这是第一次标记；false 表示之前已经退过
     */
    public boolean markRefunded(PaymentRefund refund) {
        return refunded.putIfAbsent(refund.getId(), Boolean.TRUE) == null;
    }

    /** 这笔退款单在渠道侧是否有成功记录。 */
    public boolean isRefunded(PaymentRefund refund) {
        return refunded.containsKey(refund.getId());
    }

    /** 切故障档位时清空台账，避免上一条用例的状态串到下一轮。 */
    public void clear() {
        refunded.clear();
        callsById.clear();
        refundCalls.set(0);
    }

    /** 渠道一共被调用了几次「发起退款」，用于断言不会重复退 */
    public int refundCalls() {
        return refundCalls.get();
    }

    /** 某一个退款单被发起了几次，测试里用它排除别的数据的干扰 */
    public int refundCalls(Long refundId) {
        AtomicInteger counter = callsById.get(refundId);
        return counter == null ? 0 : counter.get();
    }
}
