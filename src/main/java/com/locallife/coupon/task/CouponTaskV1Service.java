package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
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

    public void execute(Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || task.terminal() || task.getStatus() == CouponTask.CANCELLED) return;
        if (taskMapper.markRunning(taskId) == 0) return;
        task.setStatus(CouponTask.RUNNING);

        CouponTemplate tpl = templateMapper.selectById(task.getTemplateId());
        if (tpl == null || tpl.getStatus() == null || tpl.getStatus() != 1
                || !Integer.valueOf(3).equals(tpl.getSaleMode())) {
            taskMapper.fail(taskId, CouponTask.FAILED, "券模板不可用");
            return;
        }

        stockService.ensure(tpl.getId(), Math.max(0, nvl(tpl.getTotalCount()) - nvl(tpl.getIssuedCount())));
        int limit = tpl.getPerUserLimit() == null || tpl.getPerUserLimit() < 1 ? 1 : tpl.getPerUserLimit();
        int[] counters = new int[]{0, 0}; // success, failed
        int[] lastRow = new int[]{task.getReadRow() == null ? 0 : task.getReadRow()};
        Set<Long> seen = new HashSet<>();

        try {
            excelService.read(taskService.pathOf(task), row -> {
                if (row.rowNo() < (task.getStartRow() == null ? 1 : task.getStartRow())) return;
                lastRow[0] = row.rowNo();
                if (!seen.add(row.userId())) return;

                if (row.rowNo() % 100 == 0) {
                    CouponTask current = taskMapper.selectById(taskId);
                    if (current == null || current.getStatus() == CouponTask.CANCELLED) {
                        throw new TaskCancelled();
                    }
                }

                long userId = row.userId();
                if (userCouponMapper.countByRootUser(task.getRootTaskId(), userId) > 0) {
                    counters[0]++;
                    return;
                }

                User user = userMapper.selectById(userId);
                if (user == null || user.getStatus() == null || user.getStatus() != 0) {
                    counters[1]++;
                    return;
                }

                Long owned = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .eq(UserCoupon::getTemplateId, tpl.getId()));
                if (owned != null && owned >= limit) {
                    counters[1]++;
                    return;
                }

                long cache = stockService.deduct(tpl.getId(), 1);
                if (cache == 0) {
                    counters[1]++;
                    return;
                }

                int affected = templateMapper.deductIssuedCountForTask(tpl.getId());
                if (affected == 0) {
                    if (cache == 1) stockService.restore(tpl.getId(), 1);
                    counters[1]++;
                    return;
                }

                try {
                    userCouponMapper.insert(buildCoupon(task, tpl, userId));
                    counters[0]++;
                } catch (DuplicateKeyException e) {
                    // 同一 root 已经发过：把刚预扣的库存退回去，按成功处理
                    templateMapper.releaseIssuedCount(tpl.getId(), 1);
                    if (cache == 1) stockService.restore(tpl.getId(), 1);
                    counters[0]++;
                } catch (RuntimeException e) {
                    templateMapper.releaseIssuedCount(tpl.getId(), 1);
                    if (cache == 1) stockService.restore(tpl.getId(), 1);
                    counters[1]++;
                    log.warn("[定向发券V1] 单用户发券失败 taskId={} userId={}", taskId, userId, e);
                }

                if ((counters[0] + counters[1]) % 100 == 0) {
                    taskMapper.updateProgress(taskId, counters[0], counters[1], lastRow[0]);
                }
            });
        } catch (TaskCancelled e) {
            finish(taskId, CouponTask.CANCELLED, counters[0], counters[1], lastRow[0]);
            stockService.clear(tpl.getId());
            log.info("[定向发券V1] 任务取消 taskId={} success={} failed={}", taskId, counters[0], counters[1]);
            return;
        } catch (RuntimeException e) {
            log.error("[定向发券V1] 执行异常 taskId={}", taskId, e);
            taskMapper.fail(taskId, CouponTask.FAILED, truncate(e.getMessage()));
            stockService.clear(tpl.getId());
            return;
        }

        int total = nvl(task.getTotalCount());
        int status = counters[0] == total && counters[1] == 0
                ? CouponTask.SUCCESS
                : (counters[0] > 0 ? CouponTask.PARTIAL_SUCCESS : CouponTask.FAILED);
        finish(taskId, status, counters[0], counters[1], lastRow[0]);
        stockService.clear(tpl.getId());
        log.info("[定向发券V1] 完成 taskId={} status={} success={} failed={}",
                taskId, status, counters[0], counters[1]);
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

    private static final class TaskCancelled extends RuntimeException {}
}
