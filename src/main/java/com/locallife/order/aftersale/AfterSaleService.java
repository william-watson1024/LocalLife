package com.locallife.order.aftersale;

import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderQueryService;
import com.locallife.order.service.PaymentRefundQuery;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 用户售后进度查询：把「订单状态 + 最新用户退款单 + 用户填写的原因」拼成前端要的只读视图。
 * <p>
 * 退款状态只认 {@code payment_refund}，售后原因只认 {@code order_after_sale}；
 * 本服务不写任何业务状态，也不参与「能不能退款」的判定。
 * <p>
 * 时间线按真实时间排序；没有时间字段的步骤（处理中、需人工等）时间为 null，
 * 不拿 {@code updated_at} 或当前时间顶替——宁可空着，也不编造时间。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AfterSaleService {

    private final OrderQueryService orderQueryService;
    private final PaymentRefundQuery refundQuery;
    private final OrderAfterSaleMapper afterSaleMapper;

    public record RefundView(
            Long id,
            Integer status,
            String reason,
            BigDecimal amount,
            LocalDateTime createdAt,
            LocalDateTime refundedAt,
            String lastError) {}

    public record UserReason(String code, String text) {}

    public record TimelineItem(String key, String text, LocalDateTime time) {}

    public record AfterSaleView(
            String orderNo,
            Integer orderStatus,
            RefundView refund,
            UserReason userReason,
            List<TimelineItem> timeline) {}

    /**
     * 订单归属校验复用 {@link OrderQueryService#detail}：不存在/不是本人的订单统一 404，
     * 不在这里另写一套查询条件。
     */
    public AfterSaleView afterSale(Long userId, String orderNo) {
        Order order = orderQueryService.detail(userId, orderNo);
        PaymentRefundQuery.RefundSnapshot refund = refundQuery.latestUserRefund(orderNo);
        OrderAfterSale reason = afterSaleMapper.selectByOrderNo(orderNo);

        // 表按 order_no 唯一，正常不会出现别人的行；真出现了也不能把原因读给当前用户
        if (reason != null && !Objects.equals(userId, reason.getUserId())) {
            log.warn("[用户售后] 售后原因归属异常 orderNo={} userId={} rowUserId={}",
                    orderNo, userId, reason.getUserId());
            reason = null;
        }

        return new AfterSaleView(
                order.getOrderNo(),
                order.getStatus(),
                refund == null ? null : toRefundView(refund),
                reason == null ? null : new UserReason(reason.getReasonCode(), reason.getReasonText()),
                buildTimeline(order, refund));
    }

    private RefundView toRefundView(PaymentRefundQuery.RefundSnapshot refund) {
        return new RefundView(
                refund.id(),
                refund.status(),
                refund.reason(),
                refund.amount(),
                refund.createdAt(),
                refund.refundedAt(),
                refund.lastError());
    }

    /**
     * 时间线只放「确实发生过」的节点：
     * <ul>
     *   <li>支付：paid_at 有值，或订单已进入支付后的状态（历史单缺 paid_at 也不漏掉这一步）；</li>
     *   <li>申请：以退款单 createdAt 为准；</li>
     *   <li>处理中/失败/需人工没有独立时间字段，time 保持 null；</li>
     *   <li>完成：1 渠道退款、5 运营确认线下退款都以 refunded_at 为准。</li>
     * </ul>
     * 同一时间点按插入顺序稳定，null 时间排在最后。
     */
    private List<TimelineItem> buildTimeline(Order order, PaymentRefundQuery.RefundSnapshot refund) {
        List<TimelineItem> items = new ArrayList<>();
        addPaidStep(items, order);
        if (refund != null) {
            items.add(new TimelineItem("REFUND_APPLIED", "退款申请已提交", refund.createdAt()));
            addRefundStatusStep(items, refund);
        }
        items.sort(TIMELINE_ORDER);
        return items;
    }

    /** 支付：paid_at 有值，或订单已进入支付后的状态（历史单缺 paid_at 也不漏掉这一步）。 */
    private static void addPaidStep(List<TimelineItem> items, Order order) {
        int orderStatus = order.getStatus() == null ? 0 : order.getStatus();
        if (order.getPaidAt() != null || isPaidStatus(orderStatus)) {
            items.add(new TimelineItem("PAID", "订单已支付", order.getPaidAt()));
        }
    }

    /** 退款状态节点：处理中/失败/需人工没有独立时间字段，time 保持 null；完成以 refunded_at 为准。 */
    private static void addRefundStatusStep(List<TimelineItem> items, PaymentRefundQuery.RefundSnapshot refund) {
        int refundStatus = refund.status() == null ? -1 : refund.status();
        switch (refundStatus) {
            case PaymentRefundQuery.PROCESSING -> items.add(
                    new TimelineItem("REFUND_PROCESSING", "退款处理中", null));
            case PaymentRefundQuery.FAILED -> items.add(
                    new TimelineItem("REFUND_FAILED", failedText(refund.lastError()), null));
            case PaymentRefundQuery.MANUAL -> items.add(
                    new TimelineItem("REFUND_MANUAL", "退款需人工核对，请联系客服", null));
            case PaymentRefundQuery.DONE -> items.add(
                    new TimelineItem("REFUND_DONE", "退款已完成", refund.refundedAt()));
            case PaymentRefundQuery.MANUAL_DONE -> items.add(
                    new TimelineItem("REFUND_MANUAL_DONE",
                            "平台已确认退款，具体到账时间以渠道为准", refund.refundedAt()));
            default -> { }
        }
    }

    /** 同一时间点按插入顺序稳定，null 时间排在最后。 */
    private static final Comparator<TimelineItem> TIMELINE_ORDER = (a, b) -> {
        if (a.time() == null && b.time() == null) {
            return 0;
        }
        if (a.time() == null) {
            return 1;
        }
        if (b.time() == null) {
            return -1;
        }
        return a.time().compareTo(b.time());
    };

    /** 支付后的订单状态：20 已支付 / 60 已核销 / 70 退款中 / 80 已退款。 */
    private static boolean isPaidStatus(int status) {
        return status == Order.PAID || status == Order.VERIFIED
                || status == Order.REFUNDING || status == Order.REFUNDED;
    }

    private static String failedText(String lastError) {
        return StringUtils.hasText(lastError)
                ? "退款失败，系统将自动重试：" + lastError
                : "退款失败，系统将自动重试";
    }
}
