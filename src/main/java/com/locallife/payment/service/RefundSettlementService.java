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
 * 运营人工终态（{@link #settleManualRefund}）复用同一套订单/库存/券回补，
 * 只是把闸门换成 {@code 4 需人工 → 5 已退款}，把订单从 70 推到 80。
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
        if (refund.getStatus() != null && refund.getStatus() == PaymentRefund.DONE) {
            log.info("[退款结算] 已完成，幂等返回 refundId={} orderNo={}", refundId, refund.getOrderNo());
            return Result.ALREADY_DONE;
        }
        if (refund.getStatus() == null || refund.getStatus() != PaymentRefund.PROCESSING) {
            throw new IllegalStateException("退款单不在退款中，不能结算 refundId=" + refundId
                    + " status=" + refund.getStatus());
        }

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
        events.publishEvent(MerchantOrderEvent.refundSettled(settledOrder, refund));

        log.info("[退款结算] 成功 refundId={} orderNo={} amount={} reason={}",
                refundId, refund.getOrderNo(), refund.getAmount(), refund.getReason());
        return Result.SETTLED;
    }

    /**
     * 运营确认已线下退款的人工终态。
     * <p>
     * 和渠道退款的 {@link #settle} 不同，入口只有订单号：订单停在 70 退款中、退款单停在
     * 4 需人工，说明自动流程已经放弃。运营确认钱已线下退回后：
     * <ol>
     *   <li>退款单 4 → 5，写 {@code refunded_at}，清掉错误与排期；</li>
     *   <li>订单 70 → 80；</li>
     *   <li>复用用户退款的回补：按明细回补库存、按是否过期退回优惠券；</li>
     *   <li>提交后发布 {@link MerchantOrderEvent#refundSettled}，读模型落 80 / refund_status=5，
     *       用户与商家通知、售后时间线按「退款完成」展示。</li>
     * </ol>
     * 任何一步条件更新影响行数不对都抛运行时异常回滚。重复点击时订单已不在 70，
     * 直接返回业务错误，不会二次回补库存或退券。
     */
    @Transactional
    public void settleManualRefund(String orderNo) {
        Long userId = orderUserIndex.userIdOf(orderNo);
        Order order = userId == null ? null : orderMapper.selectByOrderNoForUpdate(userId, orderNo);
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在，不能确认退款");
        }
        if (order.getStatus() == null || order.getStatus() != Order.REFUNDING) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不在退款中，不能确认退款");
        }
        PaymentRefund refund = refundMapper.selectLatestUserRefund(orderNo);
        if (refund == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该订单没有用户退款单，不能确认退款");
        }
        if (refund.getStatus() == null || refund.getStatus() != PaymentRefund.MANUAL) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单不在需人工状态，不能确认退款");
        }

        // 4 → 5 是本次终态化的闸门；条件更新失败说明状态已变，抛业务错误回滚
        String previousError = refund.getLastError();
        LocalDateTime refundedAt = LocalDateTime.now();
        int refundRows = refundMapper.markManualRefunded(orderNo, refund.getId(), refundedAt);
        if (refundRows != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单状态已变化，请刷新后重试");
        }
        // 条件更新不回填实体，事件要带上终态后的状态与时间
        refund.setStatus(PaymentRefund.MANUAL_DONE);
        refund.setRefundedAt(refundedAt);
        refund.setLastError(null);

        markOrderRefunded(order, "MANUAL_REFUND");

        events.publishEvent(MerchantOrderEvent.refundSettled(order, refund));
        log.info("[人工退款] 已确认线下退款 orderNo={} refundId={} amount={} previousError={}",
                orderNo, refund.getId(), refund.getAmount(), previousError);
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
