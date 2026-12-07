package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.OrderPaymentPort;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 退款成功后的结算。
 * <p>
 * 渠道已经退钱成功，但本地还有几件事：退款单落完成，用户退款还要订单落已退款、
 * 库存/已售回补、券按过期与否退回。它们必须一起成功或一起失败，所以仍在同一个事务里。
 * <p>
 * 退款单 {@code 3 退款中 → 1 已退款} 是总闸门：只有这步命中，才允许继续动物流；
 * 重复结算读到已经是 1，直接幂等返回，绝不再回补库存或退券。
 * 订单状态、库存、券和读模型事件都通过 {@link OrderPaymentPort} 交给 order；
 * payment 只维护退款单状态。
 * <p>
 * 运营人工终态（{@link #settleManualRefund}）的闸门是 {@code 4 需人工 → 5 已退款}：
 * 用户退款复用同一套订单/库存/券回补并把订单从 70 推到 80；
 * 系统退款只终结退款单，不改变订单与物流。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundSettlementService {

    public enum Result {
        /** 本次真正完成了本地结算 */
        SETTLED,
        /** 退款单已经是完成态，幂等返回，没有动物流 */
        ALREADY_DONE
    }

    private final PaymentRefundMapper refundMapper;
    private final OrderPaymentPort orderPayment;

    @Transactional
    public Result settle(Long refundId, String orderNo) {
        // 先锁退款单：发起路径和查询路径可能同时成功，锁住后只有一个人能往下走
        PaymentRefund refund = refundMapper.selectByIdForUpdate(refundId, orderNo);
        if (refund == null) {
            throw new IllegalStateException("退款单不存在 refundId=" + refundId);
        }
        if (isAlreadyDone(refund)) {
            log.info("[退款结算] 已完成，幂等返回 refundId={} orderNo={}", refundId, refund.getOrderNo());
            return Result.ALREADY_DONE;
        }
        requireProcessing(refund, refundId);

        LocalDateTime refundedAt = LocalDateTime.now();
        int refundRows = refundMapper.update(null, new LambdaUpdateWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getId, refundId)
                .eq(PaymentRefund::getStatus, PaymentRefund.PROCESSING)
                .set(PaymentRefund::getStatus, PaymentRefund.DONE)
                .set(PaymentRefund::getRefundedAt, refundedAt)
                .set(PaymentRefund::getLastError, null)
                .set(PaymentRefund::getSettleFailCount, 0)
                .set(PaymentRefund::getNextCheckAt, null));
        if (refundRows != 1) {
            throw new IllegalStateException("退款单状态变更失败 refundId=" + refundId
                    + " rows=" + refundRows);
        }
        // 条件更新不会回填实体，事件要带上结算后的状态与时间
        refund.setStatus(PaymentRefund.DONE);
        refund.setRefundedAt(refundedAt);

        RefundSnapshot snapshot = PaymentRefundAdapter.toSnapshot(refund);
        // 只有用户主动退款才回补库存、退券；系统退款（关单/重复支付）不动物流。
        if (PaymentRefund.REASON_USER_CANCEL.equals(refund.getReason())) {
            orderPayment.settleUserRefund(snapshot, "USER_REFUND");
        } else {
            orderPayment.publishRefundSettled(orderNo, snapshot);
        }

        log.info("[退款结算] 成功 refundId={} orderNo={} amount={} reason={}",
                refundId, refund.getOrderNo(), refund.getAmount(), refund.getReason());
        return Result.SETTLED;
    }

    /** 退款单已经是完成态时直接幂等返回，绝不再回补库存或退券。 */
    private boolean isAlreadyDone(PaymentRefund refund) {
        return refund.getStatus() != null && refund.getStatus() == PaymentRefund.DONE;
    }

    /** 结算的总闸门：只有 3 退款中的退款单能被结算，其余状态说明流程已经变了。 */
    private void requireProcessing(PaymentRefund refund, Long refundId) {
        if (refund.getStatus() == null || refund.getStatus() != PaymentRefund.PROCESSING) {
            throw new IllegalStateException("退款单不在退款中，不能结算 refundId=" + refundId
                    + " status=" + refund.getStatus());
        }
    }

    /**
     * 运营确认已线下退款的人工终态，按退款类型分两条路：
     * <ul>
     *   <li><b>用户退款</b>（最新用户退款单 4 且订单 70）：退款单 4 → 5 并写 {@code refunded_at}，
     *       订单 70 → 80，复用用户退款的库存/券回补；</li>
     *   <li><b>系统退款</b>（关单到账 / 重复支付，或订单已不在 70、订单不存在）：只把该订单
     *       最新一条 status = 4 的退款单推进到 5 并写 {@code refunded_at}，不碰订单、库存、券。
     *       这类订单的库存/券在关单时已处理过，重复回补会凭空多出货。</li>
     * </ul>
     * 两条路都在事务内，条件更新影响行数不对或状态已变时抛业务错误回滚；重复点击时
     * 已经没有 status = 4 的行，直接返回业务错误，不会二次回补。
     */
    @Transactional
    public void settleManualRefund(String orderNo) {
        OrderSnapshot order = orderPayment.lockForSettlement(orderNo);
        PaymentRefund userRefund = refundMapper.selectLatestUserRefund(orderNo);

        if (order != null && order.status() != null && order.status() == OrderStatuses.REFUNDING
                && userRefund != null && userRefund.getStatus() != null
                && userRefund.getStatus() == PaymentRefund.MANUAL) {
            settleManualUserRefund(userRefund);
            return;
        }
        settleManualSystemRefund(orderNo);
    }

    /** 用户退款：退款单、订单、库存/券在同一事务里一起终态化。 */
    private void settleManualUserRefund(PaymentRefund refund) {
        String previousError = refund.getLastError();
        LocalDateTime refundedAt = LocalDateTime.now();
        int refundRows = refundMapper.markManualRefunded(refund.getOrderNo(), refund.getId(), refundedAt);
        if (refundRows != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单状态已变化，请刷新后重试");
        }
        // 条件更新不回填实体，事件要带上终态后的状态与时间
        refund.setStatus(PaymentRefund.MANUAL_DONE);
        refund.setRefundedAt(refundedAt);
        refund.setLastError(null);

        orderPayment.settleUserRefund(PaymentRefundAdapter.toSnapshot(refund), "MANUAL_REFUND");
        log.info("[人工退款] 用户退款已确认线下退款 orderNo={} refundId={} amount={} previousError={}",
                refund.getOrderNo(), refund.getId(), refund.getAmount(), previousError);
    }

    /**
     * 系统退款/兜底：只终结退款单，不碰订单、库存、券。
     * event 的 order 传 null，读模型只刷新 refund_status / refund_reason / refunded_at，
     * 不会推进订单状态。
     */
    private void settleManualSystemRefund(String orderNo) {
        PaymentRefund refund = refundMapper.selectLatestManualRefund(orderNo);
        if (refund == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单不存在或不在需人工状态");
        }
        String previousError = refund.getLastError();
        LocalDateTime refundedAt = LocalDateTime.now();
        int refundRows = refundMapper.markManualRefunded(orderNo, refund.getId(), refundedAt);
        if (refundRows != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单状态已变化，请刷新后重试");
        }
        refund.setStatus(PaymentRefund.MANUAL_DONE);
        refund.setRefundedAt(refundedAt);
        refund.setLastError(null);

        orderPayment.publishRefundSettled(orderNo, PaymentRefundAdapter.toSnapshot(refund));
        log.info("[人工退款] 系统退款已确认线下退款 orderNo={} refundId={} reason={} amount={} previousError={}",
                orderNo, refund.getId(), refund.getReason(), refund.getAmount(), previousError);
    }
}
