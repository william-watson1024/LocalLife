package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 用户主动退款申请。
 * <p>
 * 先锁订单行，再判断状态。退款申请和商户核销都在这同一行上加锁，
 * 所以「已核销不能退」和「退款中不能核销」不是靠两个接口互相谦让，而是同一把锁串行化。
 * <p>
 * 只有 {@code 20 已支付} 能进入创建流程；70/80 只做幂等回放。
 * 订单仍是 20 却已经存在退款单属于状态不一致，必须报错——否则会出现
 * 「接口说退款成功、商户还能核销」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserRefundService {

    private final OrderMapper orderMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentRefundMapper refundMapper;
    private final ApplicationEventPublisher events;

    public record RefundState(
            Long id,
            String orderNo,
            Integer status,
            String reason,
            BigDecimal amount,
            LocalDateTime createdAt,
            LocalDateTime refundedAt,
            String lastError) {}

    @Transactional
    public RefundState apply(Long userId, String orderNo) {
        Order order = orderMapper.selectByOrderNoForUpdate(userId, orderNo);
        if (order == null || order.getUserId() == null || !order.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }

        int status = order.getStatus() == null ? 0 : order.getStatus();

        if (status == Order.REFUNDING || status == Order.REFUNDED) {
            PaymentRefund refund = findUserRefund(orderNo);
            requireConsistent(order, refund);
            return toState(refund);
        }
        if (status == Order.VERIFIED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已核销，不能退款");
        }
        if (status == Order.WAIT_PAY) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单未支付，请先取消订单");
        }
        if (status == Order.CANCELLED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已取消");
        }
        if (status == Order.TIMEOUT_CLOSED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已超时");
        }
        if (status == Order.ABNORMAL) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单异常，请联系客服");
        }
        if (status != Order.PAID) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态不支持退款");
        }

        PaymentRecord payment = findSuccessfulPayment(orderNo);
        if (payment == null) {
            log.error("[用户退款] 已支付订单缺少成功支付流水 orderNo={}", orderNo);
            throw new BizException(ResultCode.BIZ_ERROR, "支付流水不存在，订单状态异常，请联系客服");
        }

        PaymentRefund existing = refundMapper.selectOne(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getPaymentId, payment.getId()));
        if (existing != null) {
            // 订单还在 20，却已经有退款单：不能回放成成功，否则订单仍可核销
            log.error("[用户退款] 订单仍为已支付但退款单已存在 orderNo={} refundId={} reason={}",
                    orderNo, existing.getId(), existing.getReason());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }

        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, Order.PAID)
                .set(Order::getStatus, Order.REFUNDING));
        if (rows != 1) {
            log.error("[用户退款] 订单状态并发变化 orderNo={} rows={}", orderNo, rows);
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态已变化，请刷新后重试");
        }

        PaymentRefund refund = new PaymentRefund();
        refund.setOrderNo(orderNo);
        refund.setPaymentId(payment.getId());
        refund.setChannel(payment.getChannel());
        refund.setAmount(payment.getAmount());
        refund.setReason(PaymentRefund.REASON_USER_CANCEL);
        refund.setStatus(PaymentRefund.WAIT);
        refundMapper.insert(refund);

        // 条件更新不回填实体：给读模型事件补上 70 和退款单快照。
        // AFTER_COMMIT 写默认库的 merchant_order；写失败只记日志，不影响退款申请。
        order.setStatus(Order.REFUNDING);
        events.publishEvent(MerchantOrderEvent.refundApplied(order, refund));

        log.info("[用户退款] 申请成功 orderNo={} refundId={} amount={}",
                orderNo, refund.getId(), refund.getAmount());
        return toState(refund);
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

    private void requireConsistent(Order order, PaymentRefund refund) {
        if (refund == null) {
            log.error("[用户退款] 退款中/已退款订单缺少用户退款单 orderNo={} status={}",
                    order.getOrderNo(), order.getStatus());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
        if (!order.getOrderNo().equals(refund.getOrderNo())
                || !PaymentRefund.REASON_USER_CANCEL.equals(refund.getReason())) {
            log.error("[用户退款] 退款单与订单不匹配 orderNo={} refundId={} refundOrderNo={} reason={}",
                    order.getOrderNo(), refund.getId(), refund.getOrderNo(), refund.getReason());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
        boolean done = refund.getStatus() != null && refund.getStatus() == PaymentRefund.DONE;
        if (order.getStatus() == Order.REFUNDED && !done) {
            log.error("[用户退款] 订单已退款但退款单未完成 orderNo={} refundStatus={}",
                    order.getOrderNo(), refund.getStatus());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
        if (order.getStatus() == Order.REFUNDING && done) {
            log.error("[用户退款] 订单退款中但退款单已完成 orderNo={}", order.getOrderNo());
            throw new BizException(ResultCode.BIZ_ERROR, "退款状态异常，请联系客服");
        }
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
