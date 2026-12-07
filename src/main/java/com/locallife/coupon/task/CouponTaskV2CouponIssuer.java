package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.notification.UserNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * V2 批次写券：一批用户组装成 user_coupon 行，优先批量入库，失败回退逐条；
 * 入库成功后发「券到账」站内通知。
 * <p>
 * 从分发主流程抽出来的原因：写券的成功/重复/失败三种结果和通知副作用是这个类自己的事，
 * 分发主流程只需要拿到「发出去多少、哪些行失败了」。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponTaskV2CouponIssuer {

    private final CouponTaskCouponWriter couponWriter;
    private final UserCouponMapper userCouponMapper;
    private final UserNotificationService userNotifications;

    /** 一次写券的结果：真正新增的数量 + 需要落失败表的行。 */
    record InsertResult(int issued, List<CouponTaskFail> fails) {}

    InsertResult insert(CouponTask task, CouponTemplate tpl, int batchNo,
                        List<CouponTaskStageUser> users) {
        List<CouponTaskFail> fails = new ArrayList<>();
        if (users.isEmpty()) {
            return new InsertResult(0, fails);
        }
        Map<Long, CouponTaskStageUser> byUser = new HashMap<>();
        List<UserCoupon> coupons = new ArrayList<>(users.size());
        for (CouponTaskStageUser user : users) {
            byUser.put(user.userId(), user);
            coupons.add(build(task, tpl, user.userId(), batchNo));
        }

        Integer inserted = insertBatch(task, batchNo, coupons);
        if (inserted != null) {
            // writer 的事务已经在返回前提交：这时写用户「券到账」通知才是安全的。
            notifyCouponReceived(tpl, coupons);
            return new InsertResult(inserted, fails);
        }
        return insertOneByOne(task, tpl, batchNo, coupons, byUser);
    }

    /** 批量入库：64 个分片组放在一个事务里，只提交两次（两个库），避免 64 次 autocommit。 */
    private Integer insertBatch(CouponTask task, int batchNo, List<UserCoupon> coupons) {
        try {
            return couponWriter.insertAll(coupons);
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 批量入库失败，回退单条 taskId={} batch={}",
                    task.getId(), batchNo, e);
            return null;
        }
    }

    /** 批量失败后的逐条兜底：重复键算已发（不重复通知），其他异常记失败明细。 */
    private InsertResult insertOneByOne(CouponTask task, CouponTemplate tpl, int batchNo,
                                        List<UserCoupon> coupons,
                                        Map<Long, CouponTaskStageUser> byUser) {
        int issued = 0;
        List<CouponTaskFail> fails = new ArrayList<>();
        List<UserCoupon> issuedCoupons = new ArrayList<>();
        for (UserCoupon coupon : coupons) {
            try {
                userCouponMapper.insert(coupon);
                issued++;
                issuedCoupons.add(coupon);
            } catch (DuplicateKeyException dup) {
                // 重试/续传时这张券本来就在，通知也已经写过，不重复写
                issued++;
            } catch (RuntimeException one) {
                fails.add(fail(task, batchNo, byUser.get(coupon.getUserId()),
                        CouponTaskFail.SYSTEM_ERROR, "入库失败"));
                log.warn("[定向发券V2] 单条插入失败 taskId={} userId={}",
                        task.getId(), coupon.getUserId(), one);
            }
        }
        notifyCouponReceived(tpl, issuedCoupons);
        return new InsertResult(issued, fails);
    }

    /**
     * 定向发券的「券到账」站内通知。
     * <p>
     * 通知是旁路：{@link UserNotificationService#pushCouponReceivedBatch} 内部吞异常，
     * 写失败只记日志，不会让已经入库的券回滚或让本批次重试。
     */
    private void notifyCouponReceived(CouponTemplate tpl, List<UserCoupon> coupons) {
        if (coupons.isEmpty()) return;
        List<UserNotificationService.CouponReceipt> receipts = new ArrayList<>(coupons.size());
        for (UserCoupon coupon : coupons) {
            receipts.add(new UserNotificationService.CouponReceipt(coupon.getUserId(), coupon.getId()));
        }
        try {
            userNotifications.pushCouponReceivedBatch(tpl.getId(), tpl.getTitle(), receipts);
        } catch (Exception e) {
            log.error("[定向发券V2] 写用户券到账通知失败 templateId={} size={}，不影响发券",
                    tpl.getId(), receipts.size(), e);
        }
    }

    private UserCoupon build(CouponTask task, CouponTemplate tpl, long userId, int batchNo) {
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
        coupon.setBatchNo(batchNo);
        coupon.setExpireAt(LocalDateTime.now().plusDays(
                tpl.getValidDays() == null || tpl.getValidDays() < 1 ? 1 : tpl.getValidDays()));
        return coupon;
    }

    private CouponTaskFail fail(CouponTask task, int batchNo, CouponTaskStageUser user,
                                String code, String reason) {
        CouponTaskFail f = new CouponTaskFail();
        f.setId(IdWorker.getId());
        f.setTaskId(task.getId());
        f.setRootTaskId(task.getRootTaskId());
        f.setMerchantId(task.getMerchantId());
        f.setBatchNo(batchNo);
        f.setUserId(user.userId());
        f.setRowNo(user.rowNo());
        f.setInputValue(String.valueOf(user.userId()));
        f.setReasonCode(code);
        f.setReason(reason);
        f.setAttemptCount(1);
        f.setStatus(CouponTaskFail.OPEN);
        return f;
    }
}
