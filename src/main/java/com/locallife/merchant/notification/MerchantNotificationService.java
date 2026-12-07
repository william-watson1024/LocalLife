package com.locallife.merchant.notification;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 商户站内通知的写入与读取。
 * <p>
 * 写入一律尽力而为：{@link #push} 内部吞掉异常只记日志，因为调用方都在支付/核销/退款/发券
 * 已经成功的路径上——通知表缺了可以再补，主流程不能被一条站内信拖成 500。
 * 幂等由数据库唯一键 {@code uk_ref} 兜底，这里不再先查后插。
 * <p>
 * 读取只按 {@code merchant_id} 过滤：merchantId 永远由 controller 从 token 上下文取，
 * 不接受前端传参，避免 A 店看到 B 店的通知。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MerchantNotificationService {

    private static final int MAX_TITLE = 64;
    private static final int MAX_CONTENT = 255;

    private final MerchantNotificationMapper mapper;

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

    public PageResult<NotificationRow> list(Long merchantId, boolean unreadOnly, PageQuery query) {
        LambdaQueryWrapper<MerchantNotification> wrapper = new LambdaQueryWrapper<MerchantNotification>()
                .eq(MerchantNotification::getMerchantId, merchantId)
                .isNull(unreadOnly, MerchantNotification::getReadAt)
                .orderByDesc(MerchantNotification::getCreatedAt)
                .orderByDesc(MerchantNotification::getId);

        Page<MerchantNotification> page = query.toPage();
        IPage<MerchantNotification> result = mapper.selectPage(page, wrapper);

        Page<NotificationRow> out = new Page<>(
                result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(MerchantNotificationService::toRow)
                .toList());
        return PageResult.of(out);
    }

    public UnreadCount unreadCount(Long merchantId) {
        Long count = mapper.selectCount(new LambdaQueryWrapper<MerchantNotification>()
                .eq(MerchantNotification::getMerchantId, merchantId)
                .isNull(MerchantNotification::getReadAt));
        return new UnreadCount(count == null ? 0 : count);
    }

    /** 单条已读；不存在或不是本店的统一 404，重复标记保持幂等。 */
    public void markRead(Long merchantId, Long id) {
        MerchantNotification row = mapper.selectById(id);
        if (row == null || !merchantId.equals(row.getMerchantId())) {
            throw new BizException(ResultCode.NOT_FOUND, "通知不存在");
        }
        if (row.getReadAt() != null) return;

        mapper.update(null, new LambdaUpdateWrapper<MerchantNotification>()
                .eq(MerchantNotification::getId, id)
                .eq(MerchantNotification::getMerchantId, merchantId)
                .isNull(MerchantNotification::getReadAt)
                .set(MerchantNotification::getReadAt, LocalDateTime.now()));
    }

    /** 本店全部未读置已读；没有未读时更新 0 行，不报错。 */
    public void markAllRead(Long merchantId) {
        mapper.update(null, new LambdaUpdateWrapper<MerchantNotification>()
                .eq(MerchantNotification::getMerchantId, merchantId)
                .isNull(MerchantNotification::getReadAt)
                .set(MerchantNotification::getReadAt, LocalDateTime.now()));
    }

    /**
     * 写一条通知。refType/refId 参与唯一键，重复事件会被空更新吞掉。
     * 任何异常只记日志，绝不外抛。
     */
    public void push(Long merchantId, NotificationMessage message) {
        if (merchantId == null || message == null || message.type() == null) return;
        try {
            MerchantNotification row = new MerchantNotification();
            row.setMerchantId(merchantId);
            row.setType(message.type());
            row.setTitle(cut(message.title(), MAX_TITLE));
            row.setContent(cut(message.content(), MAX_CONTENT));
            row.setRefType(message.refType());
            row.setRefId(message.refId());
            int rows = mapper.insertIgnore(row);
            if (rows == 0) {
                log.debug("[商家通知] 重复事件已存在，跳过 merchantId={} type={} refType={} refId={}",
                        merchantId, message.type(), message.refType(), message.refId());
            }
        } catch (Exception e) {
            log.error("[商家通知] 写入失败 merchantId={} type={} refType={} refId={}，不影响主流程",
                    merchantId, message.type(), message.refType(), message.refId(), e);
        }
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
                "订单号：" + text(orderNo) + "，检测到核销记录冲突，本次核销未生效，请联系平台核对",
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
        return hasText(taskTitle) ? taskTitle.trim() : "定向发券任务";
    }

    private static String text(String value) {
        return hasText(value) ? value : "—";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String cut(String value, int max) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
