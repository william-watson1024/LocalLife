package com.locallife.coupon;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.service.CouponService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 券发行量的并发正确性。
 * <p>
 * 核心断言只有一句：{@code issued_count} 永远不超过 {@code total_count}。
 * 把判断和自增拆成两步的写法在这组用例下必然超发，所以它同时也是那句 SQL 的回归测试。
 * <p>
 * 这些用例要真提交（多线程各自拿连接），不能用 {@code @Transactional} 回滚，
 * 所以每条用例自己造模板，跑完在 {@link #cleanup()} 里删干净。
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CouponConcurrencyTest {

    @Autowired CouponTemplateMapper templateMapper;
    @Autowired UserCouponMapper userCouponMapper;
    @Autowired CouponService couponService;

    /** 本次用例造过的模板，跑完统一清理 */
    private final List<Long> created = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : created) {
            userCouponMapper.delete(new LambdaQueryWrapper<UserCoupon>().eq(UserCoupon::getTemplateId, id));
            templateMapper.deleteById(id);
        }
        created.clear();
    }

    /** 造一个刚上架、一张都没发出去的模板 */
    private CouponTemplate newTemplate(int total) {
        CouponTemplate t = new CouponTemplate();
        t.setTitle("并发测试券");
        t.setThresholdAmount(new BigDecimal("100.00"));
        t.setDiscountAmount(new BigDecimal("20.00"));
        t.setTotalCount(total);
        t.setIssuedCount(0);
        t.setPerUserLimit(1);
        t.setValidDays(7);
        t.setStatus(1);
        templateMapper.insert(t);
        created.add(t.getId());
        return t;
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("扣减发行量：100 个线程抢 10 张，一次都不能多")
    void deductNeverOversells() throws Exception {
        CouponTemplate t = newTemplate(10);
        int threads = 100;

        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                if (templateMapper.deductIssuedCount(t.getId()) == 1) {
                    ok.incrementAndGet();
                } else {
                    soldOut.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);

        System.out.printf("%n[扣减] 线程=%d 成功=%d 售罄=%d%n", threads, ok.get(), soldOut.get());
        assertEquals(10, ok.get(), "成功次数必须正好等于总发行量");
        assertEquals(threads - 10, soldOut.get());
        assertEquals(10, templateMapper.selectById(t.getId()).getIssuedCount().intValue(),
                "issued_count 不能被加超");
    }

    @Test
    @DisplayName("领券：30 个用户抢 5 张，只有 5 个人领到")
    void receiveNeverOversells() throws Exception {
        CouponTemplate t = newTemplate(5);
        int users = 30;

        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < users; i++) {
            long userId = 60_000_000L + i;
            futures.add(pool.submit(() -> {
                go.await();
                try {
                    couponService.receive(userId, t.getId());
                    ok.incrementAndGet();
                } catch (BizException e) {
                    rejected.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);

        long issued = userCouponMapper.selectCount(
                new LambdaQueryWrapper<UserCoupon>().eq(UserCoupon::getTemplateId, t.getId()));
        System.out.printf("[领券] 用户=%d 成功=%d 失败=%d 实际发出=%d%n", users, ok.get(), rejected.get(), issued);

        assertEquals(5, ok.get(), "只能有 5 个人领到");
        assertEquals(5L, issued, "user_coupon 也必须正好 5 行");
        assertEquals(5, templateMapper.selectById(t.getId()).getIssuedCount().intValue());
    }

    @Test
    @DisplayName("下架的模板一张都发不出去")
    void disabledTemplateCannotIssue() {
        CouponTemplate t = newTemplate(10);
        t.setStatus(0);
        templateMapper.updateById(t);

        assertEquals(0, templateMapper.deductIssuedCount(t.getId()));
        assertEquals(0, templateMapper.selectById(t.getId()).getIssuedCount().intValue());
    }
}
