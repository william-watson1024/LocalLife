package com.locallife.notification;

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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户站内通知的写入与读取。
 * <p>
 * 写入一律尽力而为：{@link #push} 内部吞掉异常只记日志，因为调用方都在支付/核销/退款/发券
 * 已经成功的路径上——通知表缺了可以再补，主流程不能被一条站内信拖成 500。
 * 幂等由数据库唯一键 {@code uk_ref} 兜底，这里不再先查后插。
 * <p>
 * 读取只按 {@code user_id} 过滤：userId 永远由 controller 从 token 上下文取，
 * 不接受前端传参，避免 A 用户看到 B 用户的通知。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserNotificationService {

    private static final int MAX_TITLE = 64;
    private static final int MAX_CONTENT = 255;
    /** 定向发券一批可能上千人：按块写，单条 SQL 不随名单长度无限膨胀。 */
    private static final int BATCH_SIZE = 500;

    private final UserNotificationMapper mapper;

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

    public PageResult<NotificationRow> list(Long userId, boolean unreadOnly, PageQuery query) {
        LambdaQueryWrapper<UserNotification> wrapper = new LambdaQueryWrapper<UserNotification>()
                .eq(UserNotification::getUserId, userId)
                .isNull(unreadOnly, UserNotification::getReadAt)
                .orderByDesc(UserNotification::getCreatedAt)
                .orderByDesc(UserNotification::getId);

        Page<UserNotification> page = query.toPage();
        IPage<UserNotification> result = mapper.selectPage(page, wrapper);

        Page<NotificationRow> out = new Page<>(
                result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(UserNotificationService::toRow)
                .toList());
        return PageResult.of(out);
    }

    public UnreadCount unreadCount(Long userId) {
        Long count = mapper.selectCount(new LambdaQueryWrapper<UserNotification>()
                .eq(UserNotification::getUserId, userId)
                .isNull(UserNotification::getReadAt));
        return new UnreadCount(count == null ? 0 : count);
    }

    /** 单条已读；不存在或不是本人的统一 404，重复标记保持幂等。 */
    public void markRead(Long userId, Long id) {
        UserNotification row = mapper.selectById(id);
        if (row == null || !userId.equals(row.getUserId())) {
            throw new BizException(ResultCode.NOT_FOUND, "通知不存在");
        }
        if (row.getReadAt() != null) return;

        mapper.update(null, new LambdaUpdateWrapper<UserNotification>()
                .eq(UserNotification::getId, id)
                .eq(UserNotification::getUserId, userId)
                .isNull(UserNotification::getReadAt)
                .set(UserNotification::getReadAt, LocalDateTime.now()));
    }

    /** 本人全部未读置已读；没有未读时更新 0 行，不报错。 */
    public void markAllRead(Long userId) {
        mapper.update(null, new LambdaUpdateWrapper<UserNotification>()
                .eq(UserNotification::getUserId, userId)
                .isNull(UserNotification::getReadAt)
                .set(UserNotification::getReadAt, LocalDateTime.now()));
    }

    /**
     * 写一条通知。refType/refId 参与唯一键，重复事件会被空更新吞掉。
     * 任何异常只记日志，绝不外抛。
     */
    public void push(Long userId, NotificationMessage message) {
        if (userId == null || message == null || message.type() == null) return;
        try {
            UserNotification row = new UserNotification();
            row.setUserId(userId);
            row.setType(message.type());
            row.setTitle(cut(message.title(), MAX_TITLE));
            row.setContent(cut(message.content(), MAX_CONTENT));
            row.setRefType(message.refType());
            row.setRefId(message.refId());
            int rows = mapper.insertIgnore(row);
            if (rows == 0) {
                log.debug("[用户通知] 重复事件已存在，跳过 userId={} type={} refType={} refId={}",
                        userId, message.type(), message.refType(), message.refId());
            }
        } catch (Exception e) {
            log.error("[用户通知] 写入失败 userId={} type={} refType={} refId={}，不影响主流程",
                    userId, message.type(), message.refType(), message.refId(), e);
        }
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
            String title = cut("优惠券到账", MAX_TITLE);
            String content = cut(couponContent(couponTitle), MAX_CONTENT);
            for (int from = 0; from < receipts.size(); from += BATCH_SIZE) {
                List<CouponReceipt> chunk = receipts.subList(
                        from, Math.min(from + BATCH_SIZE, receipts.size()));
                List<UserNotification> rows = new ArrayList<>(chunk.size());
                for (CouponReceipt receipt : chunk) {
                    if (receipt.userId() == null) continue;
                    UserNotification row = new UserNotification();
                    row.setUserId(receipt.userId());
                    row.setType(UserNotification.TYPE_COUPON_RECEIVED);
                    row.setTitle(title);
                    row.setContent(content);
                    row.setRefType(UserNotification.REF_COUPON);
                    row.setRefId(couponRefId(receipt.userCouponId(), templateId, receipt.userId()));
                    rows.add(row);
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
        return hasText(couponTitle) ? couponTitle.trim() : "优惠券";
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
