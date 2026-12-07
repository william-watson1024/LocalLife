package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderItemJson;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import com.locallife.order.service.InventoryService;
import com.locallife.order.service.OrderUserIndex;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款成功后的本地结算。
 * <p>
 * 渠道已经退钱成功，但本地还有四件事要做：退款单落完成、订单落已退款、
 * 库存/已售回补、券按过期与否退回。它们必须一起成功或一起失败，
 * 所以放在同一个事务里，并且**每一步都查影响行数**——SQL 更新 0 行不会自动回滚。
 * <p>
 * 退款单 {@code 3 退款中 → 1 已退款} 是总闸门：只有这步命中，才允许继续动物流；
 * 重复结算读到已经是 1，直接幂等返回，绝不再回补库存或退券。
 * 任何一步影响行数不对就抛异常，事务回滚后退款单仍在 3，由查询路径再次确认并重试。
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
    private final OrderMapper orderMapper;
    private final UserCouponMapper userCouponMapper;
    private final InventoryService inventoryService;
    private final OrderUserIndex orderUserIndex;
    private final OrderItemJson orderItemJson;
    private final ApplicationEventPublisher events;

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

        // 只有用户主动退款才回补库存、退券；系统退款（关单/重复支付）不动物流。
        // 用户退款返回订单快照，用于提交后把 merchant_order 推到 80；
        // 系统退款没有订单状态变更，监听器只刷新退款字段。
        Order settledOrder = null;
        if (PaymentRefund.REASON_USER_CANCEL.equals(refund.getReason())) {
            settledOrder = settleUserCancel(refund);
        }
        events.publishEvent(MerchantOrderEvent.refundSettled(settledOrder, PaymentRefundAdapter.toSnapshot(refund)));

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
        Long userId = orderUserIndex.userIdOf(orderNo);
        Order order = userId == null ? null : orderMapper.selectByOrderNoForUpdate(userId, orderNo);
        PaymentRefund userRefund = refundMapper.selectLatestUserRefund(orderNo);

        if (order != null && order.getStatus() != null && order.getStatus() == Order.REFUNDING
                && userRefund != null && userRefund.getStatus() != null
                && userRefund.getStatus() == PaymentRefund.MANUAL) {
            settleManualUserRefund(order, userRefund);
            return;
        }
        settleManualSystemRefund(orderNo);
    }

    /** 用户退款：退款单、订单、库存/券在同一事务里一起终态化。 */
    private void settleManualUserRefund(Order order, PaymentRefund refund) {
        String previousError = refund.getLastError();
        LocalDateTime refundedAt = LocalDateTime.now();
        int refundRows = refundMapper.markManualRefunded(order.getOrderNo(), refund.getId(), refundedAt);
        if (refundRows != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单状态已变化，请刷新后重试");
        }
        // 条件更新不回填实体，事件要带上终态后的状态与时间
        refund.setStatus(PaymentRefund.MANUAL_DONE);
        refund.setRefundedAt(refundedAt);
        refund.setLastError(null);

        markOrderRefunded(order, "MANUAL_REFUND");

        events.publishEvent(MerchantOrderEvent.refundSettled(order, PaymentRefundAdapter.toSnapshot(refund)));
        log.info("[人工退款] 用户退款已确认线下退款 orderNo={} refundId={} amount={} previousError={}",
                order.getOrderNo(), refund.getId(), refund.getAmount(), previousError);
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

        events.publishEvent(MerchantOrderEvent.refundSettled(null, PaymentRefundAdapter.toSnapshot(refund)));
        log.info("[人工退款] 系统退款已确认线下退款 orderNo={} refundId={} reason={} amount={} previousError={}",
                orderNo, refund.getId(), refund.getReason(), refund.getAmount(), previousError);
    }

    private Order settleUserCancel(PaymentRefund refund) {
        Order order = lockRefundingOrder(refund.getOrderNo());
        markOrderRefunded(order, "USER_REFUND");
        return order;
    }

    /** 按订单号找回用户并锁定订单行；只接受 70 退款中。 */
    private Order lockRefundingOrder(String orderNo) {
        Long userId = orderUserIndex.userIdOf(orderNo);
        if (userId == null) {
            throw new IllegalStateException("退款订单不存在 orderNo=" + orderNo);
        }
        Order order = orderMapper.selectByOrderNoForUpdate(userId, orderNo);
        if (order == null) {
            throw new IllegalStateException("退款订单不存在 orderNo=" + orderNo);
        }
        if (order.getStatus() == null || order.getStatus() != Order.REFUNDING) {
            throw new IllegalStateException("订单不在退款中，不能结算 orderNo=" + orderNo
                    + " status=" + order.getStatus());
        }
        return order;
    }

    /**
     * 订单 70 → 80 并回补库存/券。库存与订单不在一个库，登记到提交后再回补；
     * 券和订单在同一个事务里，条件更新影响行数不对就抛异常回滚。
     */
    private void markOrderRefunded(Order order, String inventoryReason) {
        int orderRows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, Order.REFUNDING)
                .set(Order::getStatus, Order.REFUNDED));
        if (orderRows != 1) {
            throw new IllegalStateException("订单状态变更失败 orderNo=" + order.getOrderNo()
                    + " rows=" + orderRows);
        }

        // 多菜品：按明细逐件回补；旧单 items_json 为空时回退到 product_id/quantity。
        // 库存和订单不在一个库：订单这边提交之后再回补，失败只会少卖、不会超卖
        List<OrderItem> items = orderItemJson.resolve(order);
        inventoryService.releaseAfterCommit(order.getOrderNo(), items, inventoryReason);

        if (order.getUserCouponId() != null) {
            int couponRows = userCouponMapper.releaseAfterRefund(order.getOrderNo(), order.getUserId());
            if (couponRows != 1) {
                throw new IllegalStateException("优惠券回退失败 orderNo=" + order.getOrderNo()
                        + " couponId=" + order.getUserCouponId() + " rows=" + couponRows);
            }
        }

        // 条件更新不回填实体；返回带 80 状态的快照给读模型事件
        order.setStatus(Order.REFUNDED);
    }
}
