package com.locallife.payment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.job.RefundJob;
import com.locallife.payment.mapper.PaymentRefundMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * <p>
 * 已知干扰源：{@code @EnableScheduling} 在 {@code LocalLifeApplication} 上，
 * 整套测试跑几分钟时后台线程会反复触发 {@code runOnce()}，与本类手工触发的
 * {@code runOnce()} 抢同一张表和同一个 {@code MockPaymentGateway} 单例。
 * 这里用 {@code @BeforeEach} 先把 MOCK 渠道的退款单清空、把网关档位复位，
 * 保证任务每批只捞到本用例造的行。
 * <p>
 * 不要用 {@code @SpringBootTest(properties = ...)} 去调大 {@code payment.refund.interval-ms}：
 * properties 会生成第二个 Spring 上下文，两套 ShardingSphere + Hikari 连接池会互相耗尽
 * （实测 {@code HikariPool-2 total=10 active=10}，插入直接 30 秒超时）。
 * 彻底的做法是把 {@code @Scheduled} 收进带 {@code @ConditionalOnProperty} 的配置类，
 * 让测试能整体关掉调度；那属于产品代码改动，留待单独评审。
 */
@SpringBootTest
class RefundJobTest {

    @Autowired RefundJob refundJob;
    @Autowired PaymentRefundMapper refundMapper;
    @Autowired MockPaymentGateway gateway;

    private final List<Long> created = new ArrayList<>();

    /**
     * 开跑前先清空 MOCK 渠道的退款单并复位网关档位：
     * 后台定时任务会捞「所有到期」的退款单，别的用例/别的测试类留下的行
     * 一旦混进同一批，就会影响本类对「这批处理了几条」的判断。
     */
    @BeforeEach
    void resetRefunds() {
        refundMapper.delete(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getChannel, MockPaymentGateway.CHANNEL));
        gateway.resetRefundState(MockPaymentGateway.Mode.OK);
    }

    @AfterEach
    void cleanup() {
        for (Long id : created) refundMapper.deleteById(id);
        created.clear();
        gateway.resetRefundState(MockPaymentGateway.Mode.OK);
    }

    private PaymentRefund newRefund(int status, int retryCount) {
        return newRefund(status, retryCount, 0);
    }

    private PaymentRefund newRefund(int status, int retryCount, int queryCount) {
        PaymentRefund r = new PaymentRefund();
        r.setOrderNo("RT-" + System.nanoTime());
        r.setPaymentId(ThreadLocalRandom.current().nextLong(1_000_000_000L));
        r.setChannel(MockPaymentGateway.CHANNEL);
        r.setAmount(new BigDecimal("168.00"));
        r.setReason(PaymentRefund.REASON_ORDER_CLOSED);
        r.setStatus(status);
        r.setRetryCount(retryCount);
        r.setQueryCount(queryCount);
        refundMapper.insert(r);
        created.add(r.getId());
        backdate(r.getId(), 180);
        return r;
    }

    /** 把 updated_at 和 next_check_at 一起往前拨，绕过 min-age / 退避限制 */
    private void backdate(Long id, long seconds) {
        LocalDateTime past = LocalDateTime.now().minusSeconds(seconds);
        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getId, id)
                .set(PaymentRefund::getUpdatedAt, past)
                .set(PaymentRefund::getNextCheckAt, past));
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

    @Test
    @DisplayName("查询没结果：把下次查询时间推后，不在同一批里打转")
    void processingDefersNextQuery() {
        gateway.resetRefundState(MockPaymentGateway.Mode.PROCESSING_ALWAYS);
        PaymentRefund r = newRefund(PaymentRefund.PROCESSING, 1, 0);

        refundJob.runOnce();

        PaymentRefund after = reload(r.getId());
        assertEquals(PaymentRefund.PROCESSING, after.getStatus().intValue());
        assertEquals(1, after.getQueryCount().intValue());
        assertNotNull(after.getNextCheckAt());
        assertTrue(after.getNextCheckAt().isAfter(LocalDateTime.now()),
                "下次查询时间必须被推到将来，否则会永远占着队头");

        // 立刻再跑一轮：还没到 next_check_at，不该被再次查询
        refundJob.runOnce();
        assertEquals(1, reload(r.getId()).getQueryCount().intValue(), "退避期内不该再查");
    }

    @Test
    @DisplayName("查了很多次仍无结论：转人工，不再自动轮询")
    void manualAfterTooManyQueries() {
        gateway.resetRefundState(MockPaymentGateway.Mode.PROCESSING_ALWAYS);
        PaymentRefund r = newRefund(PaymentRefund.PROCESSING, 1, 9);

        refundJob.runOnce();

        PaymentRefund after = reload(r.getId());
        assertEquals(PaymentRefund.MANUAL, after.getStatus().intValue());
        assertNotNull(after.getLastError());
        assertTrue(after.getLastError().contains("人工"));
        assertNull(after.getNextCheckAt(), "转人工后不再排期");

        // 再跑也不该被任何路径捞到
        refundJob.runOnce();
        assertEquals(PaymentRefund.MANUAL, reload(r.getId()).getStatus().intValue());
    }

    @Test
    @DisplayName("查询候选按 next_check_at 排序，未到期的不会被选中")
    void queryCandidatesRespectNextCheck() {
        PaymentRefund due = newRefund(PaymentRefund.PROCESSING, 1, 0);
        PaymentRefund notDue = newRefund(PaymentRefund.PROCESSING, 1, 0);
        refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getId, notDue.getId())
                .set(PaymentRefund::getNextCheckAt, LocalDateTime.now().plusHours(1)));

        List<PaymentRefund> candidates = refundMapper.findToQuery(LocalDateTime.now(), 500);

        assertTrue(candidates.stream().anyMatch(x -> x.getId().equals(due.getId())));
        assertTrue(candidates.stream().noneMatch(x -> x.getId().equals(notDue.getId())),
                "还没到 next_check_at 的不能被选中");
    }
}
