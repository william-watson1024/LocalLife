package com.locallife.notification;

import com.locallife.notification.support.AbstractNotificationService;
import com.locallife.notification.support.NotificationDraft;
import com.locallife.notification.support.NotificationText;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户站内通知的写入与读取。
 * <p>
 * 写入一律尽力而为：{@code push} 内部吞掉异常只记日志，因为调用方都在支付/核销/退款/发券
 * 已经成功的路径上——通知表缺了可以再补，主流程不能被一条站内信拖成 500。
 * 幂等由数据库唯一键 {@code uk_ref} 兜底，这里不再先查后插。
 * <p>
 * 读取只按 {@code user_id} 过滤：userId 永远由 controller 从 token 上下文取，
 * 不接受前端传参，避免 A 用户看到 B 用户的通知。
 * <p>
 * 与商户通知的共性（分页、未读数、已读、幂等写入）在 {@link AbstractNotificationService} 里，
 * 本类只负责用户通知的类型常量、文案和实体适配。
 */
@Slf4j
@Service
public class UserNotificationService
        extends AbstractNotificationService<UserNotification,
                UserNotificationService.NotificationRow,
                UserNotificationService.UnreadCount> {

    /** 定向发券一批可能上千人：按块写，单条 SQL 不随名单长度无限膨胀。 */
    private static final int BATCH_SIZE = 500;

    private final UserNotificationMapper mapper;

    public UserNotificationService(UserNotificationMapper mapper) {
        super(new Table<>(mapper,
                        UserNotification::getUserId,
                        UserNotification::getId,
                        UserNotification::getReadAt,
                        UserNotification::getCreatedAt,
                        UserNotification::new,
                        UserNotification::setUserId,
                        UserNotification::setType,
                        UserNotification::setTitle,
                        UserNotification::setContent,
                        UserNotification::setRefType,
                        UserNotification::setRefId,
                        mapper::insertIgnore),
                UserNotificationService::toRow, UnreadCount::new, "[用户通知]", "userId");
        this.mapper = mapper;
    }

    /** 列表返回给前端的字段，不暴露 userId。 */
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

    /** 一笔已发出的券：定向发券批量通知时只需要这两个字段。 */
    public record CouponReceipt(Long userId, Long userCouponId) {}

    /**
     * 一条用户站内通知的内容；收件方 userId 单独作为方法参数，
     * 避免把「发给谁」和「发什么」混在一个对象里、调用时传错用户。
     */
    public record NotificationMessage(
            String type,
            String title,
            String content,
            String refType,
            String refId) {}

    /**
     * 写一条通知。refType/refId 参与唯一键，重复事件会被空更新吞掉。
     * 任何异常只记日志，绝不外抛。
     */
    public void push(Long userId, NotificationMessage message) {
        if (message == null) return;
        push(userId, new NotificationDraft(
                message.type(), message.title(), message.content(), message.refType(), message.refId()));
    }

    /**
     * 优惠券到账。refId 优先用 {@code user_coupon.id}：同一张券重复通知会被唯一键挡住；
     * 券 id 缺失（几乎不会发生）时退回「模板 + 用户」，至少同一用户同一模板只留一条。
     */
    public void pushCouponReceived(Long userId, Long userCouponId, Long templateId, String couponTitle) {
        push(userId, new NotificationMessage(
                UserNotification.TYPE_COUPON_RECEIVED, "优惠券到账",
                couponContent(couponTitle), UserNotification.REF_COUPON,
                couponRefId(userCouponId, templateId, userId)));
    }

    /**
     * 定向发券批量到账。按 {@link #BATCH_SIZE} 切块，一条多行 INSERT 写一批，
     * 避免几千人各自一次网络往返。整批失败只记日志，不影响发券结果。
     */
    public void pushCouponReceivedBatch(Long templateId, String couponTitle,
                                        List<CouponReceipt> receipts) {
        if (receipts == null || receipts.isEmpty()) return;
        try {
            String title = NotificationText.cut("优惠券到账", MAX_TITLE);
            String content = NotificationText.cut(couponContent(couponTitle), MAX_CONTENT);
            for (int from = 0; from < receipts.size(); from += BATCH_SIZE) {
                List<CouponReceipt> chunk = receipts.subList(
                        from, Math.min(from + BATCH_SIZE, receipts.size()));
                List<UserNotification> rows = new ArrayList<>(chunk.size());
                for (CouponReceipt receipt : chunk) {
                    if (receipt.userId() == null) continue;
                    rows.add(buildRow(receipt.userId(), new NotificationDraft(
                            UserNotification.TYPE_COUPON_RECEIVED, title, content,
                            UserNotification.REF_COUPON,
                            couponRefId(receipt.userCouponId(), templateId, receipt.userId()))));
                }
                if (!rows.isEmpty()) mapper.insertIgnoreBatch(rows);
            }
        } catch (Exception e) {
            log.error("[用户通知] 批量发券通知写入失败 templateId={} size={}，不影响发券结果",
                    templateId, receipts.size(), e);
        }
    }

    private static String couponContent(String couponTitle) {
        return "「" + couponName(couponTitle) + "」已放入你的账户，可在「优惠券」页查看";
    }

    private static String couponRefId(Long userCouponId, Long templateId, Long userId) {
        if (userCouponId != null) return String.valueOf(userCouponId);
        return (templateId == null ? "0" : templateId) + ":" + userId;
    }

    private static NotificationRow toRow(UserNotification row) {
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

    private static String couponName(String couponTitle) {
        return NotificationText.orDefault(couponTitle, "优惠券");
    }
}
