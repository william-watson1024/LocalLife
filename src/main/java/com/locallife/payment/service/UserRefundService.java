package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.OrderPaymentPort;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.RefundPreview;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.common.payment.RefundReasons;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 用户主动退款申请。
 * <p>
 * 先锁订单行，再判断状态。退款申请和商户核销都在这同一行上加锁，
 * 所以「已核销不能退」和「退款中不能核销」不是靠两个接口互相谦让，而是同一把锁串行化。
 * <p>
 * 只有 {@code 20 已支付} 能进入创建流程；70/80 只做幂等回放。
 * 订单仍是 20 却已经存在退款单属于状态不一致，必须报错——否则会出现
 * 「接口说退款成功、商户还能核销」。
 * <p>
 * 订单行锁、状态机和读模型/售后事件都通过 {@link OrderPaymentPort} 交给 order；
 * payment 只维护退款单和支付流水。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserRefundService {

    private final OrderPaymentPort orderPayment;
    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentRefundMapper refundMapper;

    public record RefundState(
            Long id,
            String orderNo,
            Integer status,
            String reason,
            BigDecimal amount,
            LocalDateTime createdAt,
            LocalDateTime refundedAt,
            String lastError) {}

    /**
     * 旧调用：不带退款原因。委托给四参重载并落到默认原因「其他」，
     * 保证老客户端、Agent 旧调用和已有测试不需要改就能继续用。
     */
    @Transactional
    public RefundState apply(Long userId, String orderNo) {
        return apply(userId, orderNo, RefundReasons.DEFAULT, null);
    }

    /**
     * 带售后原因的退款申请。原因只做轻量校验和归一化，不参与退款状态判定；
     * 校验失败在锁订单之前抛出，不会留下半条状态。
     */
    @Transactional
    public RefundState apply(Long userId, String orderNo, String reasonCode, String reasonText) {
        String code = normalizeReasonCode(reasonCode);
        String text = normalizeReasonText(reasonText);

        OrderSnapshot order = lockUserOrder(userId, orderNo);
        int status = order.status() == null ? 0 : order.status();

        if (isRefundInProgress(status)) {
            return replayRefund(orderNo, order);
        }
        PaymentRecord payment = requireRefundPayment(orderNo, status);
        markOrderRefunding(order, orderNo);
        PaymentRefund refund = createRefund(orderNo, payment);
        publishRefundEvents(order, refund, code, text);

        log.info("[用户退款] 申请成功 orderNo={} refundId={} amount={} reasonCode={}",
                orderNo, refund.getId(), refund.getAmount(), code);
        return toState(refund);
    }

    /** 不锁单、不预留资格，正式申请仍在锁内重新检查。 */
    @Transactional(readOnly = true)
    public RefundPreview preview(Long userId, String orderNo) {
        OrderSnapshot order = orderPayment.findForPay(userId, orderNo);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        int status = order.status() == null ? 0 : order.status();
        if (status != OrderStatuses.PAID) {
            return new RefundPreview(orderNo, false, null, rejectionReason(status));
        }
        PaymentRecord payment = requireRefundPayment(orderNo, status);
        return new RefundPreview(orderNo, true, payment.getAmount(), null);
    }

    private PaymentRecord requireRefundPayment(String orderNo, int status) {
        if (status != OrderStatuses.PAID) {
            throw new BizException(ResultCode.BIZ_ERROR, rejectionReason(status));
        }

        PaymentRecord payment = findSuccessfulPayment(orderNo);
        if (payment == null) {
            log.error("[用户退款] 已支付订单缺少成功支付流水 orderNo={}", orderNo);
            throw new BizException(ResultCode.BIZ_ERROR, "支付流水不存在，订单状态异常，请联系客服");
        }

        rejectExistingRefund(orderNo, payment);
        return payment;
    }

    /** 按 (user_id, order_no) 锁订单行；不存在或不属于该用户都按「订单不存在」处理。 */
    private OrderSnapshot lockUserOrder(Long userId, String orderNo) {
        OrderSnapshot order = orderPayment.lockUserOrder(userId, orderNo);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return order;
    }

    /** 70/80 的订单不再创建新退款单，只做幂等回放。 */
    private static boolean isRefundInProgress(int status) {
        return status == OrderStatuses.REFUNDING || status == OrderStatuses.REFUNDED;
    }

    /** 幂等回放：退款单必须存在、与订单一致，且状态与订单对得上。 */
    private RefundState replayRefund(String orderNo, OrderSnapshot order) {
        PaymentRefund refund = findUserRefund(orderNo);
        requireConsistent(order, refund);
        return toState(refund);
    }

    /** 只有 20 已支付能进入创建流程，其余状态按原有业务文案拒绝。 */
    private static String rejectionReason(int status) {
        return switch (status) {
            case OrderStatuses.REFUNDING -> "订单退款中，请查看售后进度";
            case OrderStatuses.REFUNDED -> "订单已退款";
            case OrderStatuses.VERIFIED -> "订单已核销，不能退款";
            case OrderStatuses.WAIT_PAY -> "订单未支付，请先取消订单";
            case OrderStatuses.CANCELLED -> "订单已取消";
            case OrderStatuses.TIMEOUT_CLOSED -> "订单已超时";
            case OrderStatuses.ABNORMAL -> "订单异常，请联系客服";
            default -> "订单状态不支持退款";
        };
    }

    /** 订单还在 20，却已经有退款单：不能回放成成功，否则订单仍可核销。 */
    private void rejectExistingRefund(String orderNo, PaymentRecord payment) {
        PaymentRefund existing = refundMapper.selectOne(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getPaymentId, payment.getId()));
        if (existing != null) {
            log.error("[用户退款] 订单仍为已支付但退款单已存在 orderNo={} refundId={} reason={}",
                    orderNo, existing.getId(), existing.getReason());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
    }

    /** 20 → 70 的条件更新；影响行数不是 1 说明订单状态被并发改过。 */
    private void markOrderRefunding(OrderSnapshot order, String orderNo) {
        if (!orderPayment.markRefunding(order)) {
            log.error("[用户退款] 订单状态并发变化 orderNo={}", orderNo);
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态已变化，请刷新后重试");
        }
    }

    /** 新建待处理的用户退款单，金额/渠道取自那笔成功的支付流水。 */
    private PaymentRefund createRefund(String orderNo, PaymentRecord payment) {
        PaymentRefund refund = new PaymentRefund();
        refund.setOrderNo(orderNo);
        refund.setPaymentId(payment.getId());
        refund.setChannel(payment.getChannel());
        refund.setAmount(payment.getAmount());
        refund.setReason(PaymentRefund.REASON_USER_CANCEL);
        refund.setStatus(PaymentRefund.WAIT);
        if (refundMapper.insert(refund) != 1) {
            log.error("[用户退款] 退款单写入失败 orderNo={}", orderNo);
            throw new BizException(ResultCode.SYSTEM_ERROR, "退款单创建失败");
        }
        return refund;
    }

    /**
     * 条件更新不回填实体：给读模型事件补上 70 和退款单快照；
     * 售后原因同事务发布，提交后才落库，幂等回放不重复发布。
     */
    private void publishRefundEvents(OrderSnapshot order, PaymentRefund refund, String code, String text) {
        orderPayment.publishRefundApplied(order, PaymentRefundAdapter.toSnapshot(refund), code, text);
    }

    /** 只认最早一条成功流水：它才是把订单从 10 推到 20 的那笔钱。 */
    private PaymentRecord findSuccessfulPayment(String orderNo) {
        return paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOrderNo, orderNo)
                .eq(PaymentRecord::getStatus, PaymentRecord.STATUS_OK)
                .orderByAsc(PaymentRecord::getId)
                .last("LIMIT 1"));
    }

    private PaymentRefund findUserRefund(String orderNo) {
        return refundMapper.selectOne(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId)
                .last("LIMIT 1"));
    }

    private void requireConsistent(OrderSnapshot order, PaymentRefund refund) {
        if (refund == null) {
            log.error("[用户退款] 退款中/已退款订单缺少用户退款单 orderNo={} status={}",
                    order.orderNo(), order.status());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
        requireRefundMatchesOrder(order, refund);
        requireStatusAgreement(order, refund);
    }

    /** 退款单必须属于这张订单，且确实是「用户主动退款」那一类。 */
    private void requireRefundMatchesOrder(OrderSnapshot order, PaymentRefund refund) {
        if (!order.orderNo().equals(refund.getOrderNo())
                || !PaymentRefund.REASON_USER_CANCEL.equals(refund.getReason())) {
            log.error("[用户退款] 退款单与订单不匹配 orderNo={} refundId={} refundOrderNo={} reason={}",
                    order.orderNo(), refund.getId(), refund.getOrderNo(), refund.getReason());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
    }

    /** 订单 80 要求退款单已到终态，订单 70 要求退款单尚未完成，两者不能错位。 */
    private void requireStatusAgreement(OrderSnapshot order, PaymentRefund refund) {
        // 1 渠道已退款、5 运营已确认线下退款，都是「订单到 80」对应的退款单终态
        boolean done = refund.getStatus() != null
                && (refund.getStatus() == PaymentRefund.DONE
                || refund.getStatus() == PaymentRefund.MANUAL_DONE);
        if (order.status() == OrderStatuses.REFUNDED && !done) {
            log.error("[用户退款] 订单已退款但退款单未完成 orderNo={} refundStatus={}",
                    order.orderNo(), refund.getStatus());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
        if (order.status() == OrderStatuses.REFUNDING && done) {
            log.error("[用户退款] 订单退款中但退款单已完成 orderNo={}", order.orderNo());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
    }

    /**
     * 原因归一化：允许大小写差异和首尾空格；空值落到默认「其他」。
     * 四个枚举之外一律 400，避免脏数据写进默认库。
     */
    private static String normalizeReasonCode(String reasonCode) {
        if (!StringUtils.hasText(reasonCode)) {
            return RefundReasons.DEFAULT;
        }
        String code = reasonCode.trim().toUpperCase(Locale.ROOT);
        if (!RefundReasons.CODES.contains(code)) {
            throw new BizException(ResultCode.PARAM_ERROR, "退款原因不正确");
        }
        return code;
    }

    /** 补充说明：空白按未填写存 null，避免把无意义的空格写进表里。 */
    private static String normalizeReasonText(String reasonText) {
        if (!StringUtils.hasText(reasonText)) {
            return null;
        }
        String text = reasonText.trim();
        if (text.length() > RefundReasons.MAX_TEXT) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "退款说明不能超过 " + RefundReasons.MAX_TEXT + " 字");
        }
        return text;
    }

    private RefundState toState(PaymentRefund refund) {
        return new RefundState(
                refund.getId(),
                refund.getOrderNo(),
                refund.getStatus(),
                refund.getReason(),
                refund.getAmount(),
                refund.getCreatedAt(),
                refund.getRefundedAt(),
                refund.getLastError());
    }
}
