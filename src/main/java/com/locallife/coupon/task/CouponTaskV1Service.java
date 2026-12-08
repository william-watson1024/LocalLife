package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.support.CouponNotificationPort;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

/**
 * V1 执行器：一条 MQ 消息里逐行读 Excel、逐人扣库存、逐人插券。
 * 它是可用的最小闭环，但网络往返多、没有断点、失败不可见；V2 用读取/分发两段替代。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskV1Service {

    private final CouponTaskMapper taskMapper;
    private final CouponTemplateMapper templateMapper;
    private final UserCouponMapper userCouponMapper;
    private final UserMapper userMapper;
    private final CouponTaskExcelService excelService;
    private final CouponTaskStockService stockService;
    private final CouponTaskService taskService;
    private final CouponNotificationPort couponNotifications;

    public void execute(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || task.terminal() || task.getStatus() == CouponTask.CANCELLED) {
            return;
        }
        if (taskMapper.markRunning(taskId) == 0) {
            return;
        }
        task.setStatus(CouponTask.RUNNING);

        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (!isUsable(tpl)) {
            taskMapper.fail(taskId, CouponTask.FAILED, "券模板不可用");
            return;
        }

        stockService.ensure(tpl.getId(), Math.max(0, nvl(tpl.getTotalCount()) - nvl(tpl.getIssuedCount())));
        V1Execution run = new V1Execution(task, tpl, limitOf(tpl));

        try {
            excelService.read(taskService.pathOf(task), row -> handleRow(task, run, row));
        } catch (TaskCancelled e) {
            finish(taskId, CouponTask.CANCELLED, run.success, run.failed, run.lastRow);
            stockService.clear(tpl.getId());
            log.info("[定向发券V1] 任务取消 taskId={} success={} failed={}", taskId, run.success, run.failed);
            return;
        } catch (RuntimeException e) {
            log.error("[定向发券V1] 执行异常 taskId={}", taskId, e);
            taskMapper.fail(taskId, CouponTask.FAILED, truncate(e.getMessage()));
            stockService.clear(tpl.getId());
            return;
        }

        int status = finalStatus(task, run);
        finish(taskId, status, run.success, run.failed, run.lastRow);
        stockService.clear(tpl.getId());
        log.info("[定向发券V1] 完成 taskId={} status={} success={} failed={}",
                taskId, status, run.success, run.failed);
        log.info("[定向发券V1][profile] taskId={} root={}ms user={}ms limit={}ms redis={}ms dbDeduct={}ms insert={}ms progress={}ms",
                taskId, run.cost[0] / 1_000_000, run.cost[1] / 1_000_000, run.cost[2] / 1_000_000,
                run.cost[3] / 1_000_000, run.cost[4] / 1_000_000, run.cost[5] / 1_000_000,
                run.cost[6] / 1_000_000);
    }

    /**
     * 单行处理：跳过、幂等、用户可用性、限领、库存、写券，一步失败就记对应计数后返回。
     * 顺序与原实现一致，异常仍由 {@link TaskCancelled} 冒泡到 execute 的取消分支。
     */
    private void handleRow(CouponTask task, V1Execution run, CouponTaskExcelService.Row row) {
        if (shouldSkip(run, row)) {
            return;
        }
        if (isCancelled(task.getId(), row.rowNo())) {
            throw new TaskCancelled();
        }
        if (countRootIssued(task, run, row.userId()) > 0) {
            run.success++;
            return;
        }
        if (!isActiveUser(run, row.userId())) {
            run.failed++;
            return;
        }
        if (reachedLimit(task, run, row.userId())) {
            run.failed++;
            return;
        }
        if (!deductStock(run)) {
            run.failed++;
            return;
        }
        issueCoupon(task, run, row.userId());
        if (run.total() % 100 == 0) {
            persistProgress(task.getId(), run);
        }
    }

    /** 断点之前的行只补进重读集合；同一个人在本次执行里只处理一次。 */
    private static boolean shouldSkip(V1Execution run, CouponTaskExcelService.Row row) {
        if (row.rowNo() < run.startRow) {
            // 断点之前的行也要进 seen：同一 userId 在断点后再次出现时不再处理
            run.seen.add(row.userId());
            return true;
        }
        run.lastRow = row.rowNo();
        return !run.seen.add(row.userId());
    }

    /** 每 100 行查一次任务状态：已接受“取消最坏延迟 100 行”，换取更少的 DB 点查。 */
    private boolean isCancelled(Long taskId, int rowNo) {
        if (rowNo % 100 != 0) {
            return false;
        }
        CouponTask current = taskMapper.selectById(taskId);
        return current == null || current.getStatus() == CouponTask.CANCELLED;
    }

    private int countRootIssued(CouponTask task, V1Execution run, long userId) {
        long t = System.nanoTime();
        int issued = userCouponMapper.countByRootUser(task.getRootTaskId(), userId);
        run.cost[0] += System.nanoTime() - t;
        return issued;
    }

    private boolean isActiveUser(V1Execution run, long userId) {
        long t = System.nanoTime();
        User user = userMapper.selectById(userId);
        run.cost[1] += System.nanoTime() - t;
        return user != null && user.getStatus() != null && user.getStatus() == 0;
    }

    private boolean reachedLimit(CouponTask task, V1Execution run, long userId) {
        long t = System.nanoTime();
        Long owned = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getTemplateId, task.getTemplateId()));
        run.cost[2] += System.nanoTime() - t;
        return owned != null && owned >= run.limit;
    }

    /** Redis 预扣 + DB 条件扣减；DB 扣不到时把 Redis 的那一张退回去。 */
    private boolean deductStock(V1Execution run) {
        long t = System.nanoTime();
        long cache = stockService.deduct(run.template.getId(), 1);
        run.cost[3] += System.nanoTime() - t;
        run.cache = cache;
        if (cache == 0) {
            return false;
        }

        t = System.nanoTime();
        int affected = templateMapper.deductIssuedCountForTask(run.template.getId());
        run.cost[4] += System.nanoTime() - t;
        if (affected != 0) {
            return true;
        }
        if (cache == 1) {
            stockService.restore(run.template.getId(), 1);
        }
        return false;
    }

    private void issueCoupon(CouponTask task, V1Execution run, long userId) {
        long t = System.nanoTime();
        UserCoupon coupon = buildCoupon(task, run.template, userId);
        try {
            userCouponMapper.insert(coupon);
        } catch (DuplicateKeyException e) {
            // 同一 root 已经发过：把刚预扣的库存退回去，按成功处理
            returnIssuedStock(run);
            run.success++;
            return;
        } catch (RuntimeException e) {
            returnIssuedStock(run);
            run.failed++;
            log.warn("[定向发券V1] 单用户发券失败 taskId={} userId={}", task.getId(), userId, e);
            return;
        }
        run.success++;
        // 通知是旁路：券已落库，通知失败只记日志，不能回补库存或改计数
        try {
            couponNotifications.pushReceived(userId, coupon.getId(),
                    run.template.getId(), run.template.getTitle());
        } catch (RuntimeException e) {
            log.warn("[定向发券V1] 券到账通知失败 taskId={} userId={}", task.getId(), userId, e);
        }
        run.cost[5] += System.nanoTime() - t;
    }

    /** 写券失败要把模板已发数和 Redis 预扣都退掉，保持两边一致。 */
    private void returnIssuedStock(V1Execution run) {
        templateMapper.releaseIssuedCount(run.template.getId(), 1);
        if (run.cache == 1) {
            stockService.restore(run.template.getId(), 1);
        }
    }

    private void persistProgress(Long taskId, V1Execution run) {
        long t = System.nanoTime();
        taskMapper.updateProgress(taskId, run.success, run.failed, run.lastRow);
        run.cost[6] += System.nanoTime() - t;
    }

    /** 全部成功才算 SUCCESS；发出去过就算部分成功；一条都没发出去算失败。 */
    private static int finalStatus(CouponTask task, V1Execution run) {
        int total = nvl(task.getTotalCount());
        if (run.success == total && run.failed == 0) {
            return CouponTask.SUCCESS;
        }
        return run.success > 0 ? CouponTask.PARTIAL_SUCCESS : CouponTask.FAILED;
    }

    private static boolean isUsable(CouponTemplate tpl) {
        return tpl != null && tpl.getStatus() != null && tpl.getStatus() == 1
                && Integer.valueOf(3).equals(tpl.getSaleMode());
    }

    private static int limitOf(CouponTemplate tpl) {
        return tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1 ? 1 : tpl.getPerUserLimit();
    }

    private void finish(Long taskId, int status, int success, int failed, int readRow) {
        taskMapper.finish(taskId, status, success, failed, readRow);
    }

    private UserCoupon buildCoupon(CouponTask task, CouponTemplate tpl, long userId) {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(IdWorker.getId());
        coupon.setUserId(userId);
        coupon.setTemplateId(tpl.getId());
        coupon.setMerchantId(tpl.getMerchantId());
        coupon.setThresholdAmount(tpl.getThresholdAmount());
        coupon.setDiscountAmount(tpl.getDiscountAmount());
        coupon.setStatus(0);
        coupon.setTaskId(task.getId());
        coupon.setRootTaskId(task.getRootTaskId());
        coupon.setBatchNo(null);
        coupon.setExpireAt(LocalDateTime.now().plusDays(
                tpl.getValidDays() == null || tpl.getValidDays() < 1 ? 1 : tpl.getValidDays()));
        return coupon;
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static String truncate(String message) {
        if (message == null || message.isBlank()) return "执行异常";
        return message.length() > 240 ? message.substring(0, 240) : message;
    }

    /** 逐行循环里的取消信号：用运行时异常跳出 EasyExcel 的读回调。 */
    private static final class TaskCancelled extends RuntimeException {}

    /** 单次执行的可变状态：计数、断点、去重集合、库存预扣结果和分段耗时。 */
    private static final class V1Execution {

        private final CouponTemplate template;
        private final int startRow;
        private final int limit;
        private final Set<Long> seen = new HashSet<>();
        private final long[] cost = new long[7];
        private int success;
        private int failed;
        private int lastRow;
        private long cache;

        private V1Execution(CouponTask task, CouponTemplate template, int limit) {
            this.template = template;
            this.limit = limit;
            this.startRow = task.getStartRow() == null ? 1 : task.getStartRow();
            this.lastRow = task.getReadRow() == null ? 0 : task.getReadRow();
        }

        private int total() {
            return success + failed;
        }
    }
}
