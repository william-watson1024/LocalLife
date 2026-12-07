package com.locallife.merchant.notification;

import com.locallife.notification.support.AbstractNotificationService;
import com.locallife.notification.support.NotificationDraft;
import com.locallife.notification.support.NotificationText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 商户站内通知的写入与读取。
 * <p>
 * 写入一律尽力而为：{@code push} 内部吞掉异常只记日志，因为调用方都在支付/核销/退款/发券
 * 已经成功的路径上——通知表缺了可以再补，主流程不能被一条站内信拖成 500。
 * 幂等由数据库唯一键 {@code uk_ref} 兜底，这里不再先查后插。
 * <p>
 * 读取只按 {@code merchant_id} 过滤：merchantId 永远由 controller 从 token 上下文取，
 * 不接受前端传参，避免 A 店看到 B 店的通知。
 * <p>
 * 与用户通知的共性（分页、未读数、已读、幂等写入）在 {@link AbstractNotificationService} 里，
 * 本类只负责商户通知的类型常量、文案和实体适配。
 */
@Service
public class MerchantNotificationService
        extends AbstractNotificationService<MerchantNotification,
                MerchantNotificationService.NotificationRow,
                MerchantNotificationService.UnreadCount> {

    public MerchantNotificationService(MerchantNotificationMapper mapper) {
        super(new Table<>(mapper,
                        MerchantNotification::getMerchantId,
                        MerchantNotification::getId,
                        MerchantNotification::getReadAt,
                        MerchantNotification::getCreatedAt,
                        MerchantNotification::new,
                        MerchantNotification::setMerchantId,
                        MerchantNotification::setType,
                        MerchantNotification::setTitle,
                        MerchantNotification::setContent,
                        MerchantNotification::setRefType,
                        MerchantNotification::setRefId,
                        mapper::insertIgnore),
                MerchantNotificationService::toRow, UnreadCount::new, "[商家通知]", "merchantId");
    }

    /** 列表返回给前端的字段，不暴露 merchantId。 */
    public record NotificationRow(
            Long id,
            String type,
            String title,
            String content,
            String refType,
            String refId,
            LocalDateTime readAt,
            LocalDateTime createdAt) {}

    /** 未读数契约：{@code { count: n }}。 */
    public record UnreadCount(long count) {}

    /**
     * 一条站内通知的内容；收件方 merchantId 单独作为方法参数，
     * 避免把「发给谁」和「发什么」混在一个对象里、调用时传错店铺。
     */
    public record NotificationMessage(
            String type,
            String title,
            String content,
            String refType,
            String refId) {}

    /** 定向发券收尾通知的内容（全部成功 / 部分成功）。 */
    public record CouponTaskDoneNotice(
            Long taskId,
            String taskTitle,
            boolean partial,
            int successCount,
            int failedCount) {}

    /**
     * 写一条通知。refType/refId 参与唯一键，重复事件会被空更新吞掉。
     * 任何异常只记日志，绝不外抛。
     */
    public void push(Long merchantId, NotificationMessage message) {
        if (message == null) return;
        push(merchantId, new NotificationDraft(
                message.type(), message.title(), message.content(), message.refType(), message.refId()));
    }

    /**
     * 核销记录唯一键冲突：数据不一致，本次核销会回滚。
     * <p>
     * 必须用 {@code REQUIRES_NEW}：调用方所在事务马上会因为抛出的业务异常回滚，
     * 如果通知跟着一起回滚就白写了。独立事务提交后，即使外层核销回滚，通知仍然保留。
     * 这里已经捕获异常，写通知失败不会替换掉调用方原本要抛的「核销记录冲突」。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notifyVerifyConflict(Long merchantId, String orderNo) {
        push(merchantId, new NotificationMessage(
                MerchantNotification.TYPE_VERIFY_CONFLICT,
                "核销记录冲突",
                "订单号：" + NotificationText.text(orderNo) + "，检测到核销记录冲突，本次核销未生效，请联系平台核对",
                MerchantNotification.REF_VERIFY,
                orderNo));
    }

    /** 定向发券完成（全部成功或部分成功）。 */
    public void notifyCouponTaskDone(Long merchantId, CouponTaskDoneNotice notice) {
        String title = notice.partial() ? "定向发券部分完成" : "定向发券已完成";
        String content = "任务「" + taskName(notice.taskTitle()) + "」"
                + (notice.partial() ? "部分完成" : "已完成")
                + "：成功 " + notice.successCount() + " 人，失败 " + notice.failedCount() + " 人";
        push(merchantId, new NotificationMessage(MerchantNotification.TYPE_COUPON_TASK_DONE, title, content,
                MerchantNotification.REF_COUPON_TASK,
                notice.taskId() == null ? null : String.valueOf(notice.taskId())));
    }

    /** 定向发券失败。 */
    public void notifyCouponTaskFailed(Long merchantId, Long taskId, String taskTitle,
                                       int successCount, int failedCount) {
        String content = "任务「" + taskName(taskTitle) + "」执行失败"
                + "：成功 " + successCount + " 人，失败 " + failedCount + " 人，请到定向发券页查看原因";
        push(merchantId, new NotificationMessage(MerchantNotification.TYPE_COUPON_TASK_FAILED,
                "定向发券失败", content, MerchantNotification.REF_COUPON_TASK,
                taskId == null ? null : String.valueOf(taskId)));
    }

    private static NotificationRow toRow(MerchantNotification row) {
        return new NotificationRow(
                row.getId(),
                row.getType(),
                row.getTitle(),
                row.getContent(),
                row.getRefType(),
                row.getRefId(),
                row.getReadAt(),
                row.getCreatedAt());
    }

    private static String taskName(String taskTitle) {
        return NotificationText.orDefault(taskTitle, "定向发券任务");
    }
}
