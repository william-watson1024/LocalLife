package com.locallife.payment;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.job.RefundJob;
import com.locallife.payment.mapper.PaymentRefundMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 退款任务：发起、失败、重试上限、超时转查询、并发抢占。
 * <p>
 * 每条用例自己造退款单，并把 {@code updated_at} 往前拨，
 * 否则会被 {@code min-age-seconds}（默认 30 秒）挡住，任务一条都捞不到。
 */
@SpringBootTest
class RefundJobTest {

    @Autowired RefundJob refundJob;
    @Autowired PaymentRefundMapper refundMapper;
    @Autowired MockPaymentGateway gateway;

    private final List<Long> created = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : created) refundMapper.deleteById(id);
        created.clear();
        gateway.resetRefundState(MockPaymentGateway.Mode.OK);
    }

    private PaymentRefund newRefund(int status, int retryCount) {
        PaymentRefund r = new PaymentRefund();
        r.setOrderNo("RT-" + System.nanoTime());
        r.setPaymentId(ThreadLocalRandom.current().nextLong(1_000_000_000L));
        r.setChannel(MockPaymentGateway.CHANNEL);
        r.setAmount(new BigDecimal("168.00"));
        r.setReason(PaymentRefund.REASON_ORDER_CLOSED);
        r.setStatus(status);
        r.setRetryCount(retryCount);
        refundMapper.insert(r);
        created.add(r.getId());
        backdate(r.getId(), 180);
        return r;
    }

    /** 把 updated_at 往前拨，绕过 min-age 限制 */
    private void backdate(Long id, long seconds) {
        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getId, id)
                .set(PaymentRefund::getUpdatedAt, LocalDateTime.now().minusSeconds(seconds)));
    }

    private PaymentRefund reload(Long id) {
        return refundMapper.selectById(id);
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("正常退款：待退款 → 已退款，记下时间和尝试次数")
    void refundSucceeds() {
        PaymentRefund r = newRefund(PaymentRefund.WAIT, 0);

        refundJob.runOnce();

        PaymentRefund after = reload(r.getId());
        assertEquals(PaymentRefund.DONE, after.getStatus().intValue());
        assertNotNull(after.getRefundedAt(), "要记下退款成功时间");
        assertEquals(1, after.getRetryCount().intValue());
        assertNull(after.getLastError());
    }

    @Test
    @DisplayName("渠道拒绝：转失败并记下原因")
    void channelFailureMarksFailed() {
        gateway.resetRefundState(MockPaymentGateway.Mode.FAIL);
        PaymentRefund r = newRefund(PaymentRefund.WAIT, 0);

        refundJob.runOnce();

        PaymentRefund after = reload(r.getId());
        assertEquals(PaymentRefund.FAILED, after.getStatus().intValue());
        assertNotNull(after.getLastError());
        assertEquals(1, after.getRetryCount().intValue());
    }

    @Test
    @DisplayName("失败后会重试，次数累加")
    void retriesAfterFailure() {
        gateway.resetRefundState(MockPaymentGateway.Mode.FAIL);
        PaymentRefund r = newRefund(PaymentRefund.WAIT, 0);
        refundJob.runOnce();
        assertEquals(PaymentRefund.FAILED, reload(r.getId()).getStatus().intValue());

        // 退避：模拟 30 秒后再跑一轮
        backdate(r.getId(), 120);
        refundJob.runOnce();

        PaymentRefund after = reload(r.getId());
        assertEquals(2, after.getRetryCount().intValue(), "第二次尝试");
        assertEquals(PaymentRefund.FAILED, after.getStatus().intValue());
    }

    @Test
    @DisplayName("超过重试上限后不再自动尝试")
    void stopsAtMaxRetry() {
        PaymentRefund r = newRefund(PaymentRefund.FAILED, 5);

        refundJob.runOnce();

        PaymentRefund after = reload(r.getId());
        assertEquals(PaymentRefund.FAILED, after.getStatus().intValue());
        assertEquals(5, after.getRetryCount().intValue(), "不能再涨");
        assertEquals(0, gateway.refundCalls(r.getId()), "根本不该调渠道");
    }

    @Test
    @DisplayName("超时后只能查、不能重复发起，查到成功才算完成")
    void timeoutThenQuery() {
        gateway.resetRefundState(MockPaymentGateway.Mode.TIMEOUT_ONCE);
        PaymentRefund r = newRefund(PaymentRefund.WAIT, 0);

        refundJob.runOnce();
        assertEquals(PaymentRefund.PROCESSING, reload(r.getId()).getStatus().intValue(),
                "响应丢了，只能进「退款中」");

        backdate(r.getId(), 120);
        refundJob.runOnce();

        assertEquals(PaymentRefund.DONE, reload(r.getId()).getStatus().intValue());
        assertEquals(1, gateway.refundCalls(r.getId()),
                "渠道只该被调用一次「发起退款」，第二次走的是查询");
    }

    @Test
    @DisplayName("并发抢同一条：只有一个实例真正发起")
    void concurrentClaimOnlyOneWins() throws Exception {
        gateway.resetRefundState(MockPaymentGateway.Mode.OK);
        PaymentRefund r = newRefund(PaymentRefund.WAIT, 0);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                refundJob.runOnce();
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(PaymentRefund.DONE, reload(r.getId()).getStatus().intValue());
        assertEquals(1, gateway.refundCalls(r.getId()), "同一个退款单不能被发起两次");
    }

    @Test
    @DisplayName("已退款的不再被捞出来")
    void doneIsNotPicked() {
        PaymentRefund r = newRefund(PaymentRefund.DONE, 1);

        refundJob.runOnce();

        assertEquals(PaymentRefund.DONE, reload(r.getId()).getStatus().intValue());
        assertEquals(0, gateway.refundCalls(r.getId()));
    }
}
