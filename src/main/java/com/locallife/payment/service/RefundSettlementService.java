package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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

    private Order settleUserCancel(PaymentRefund refund) {
        Long userId = orderUserIndex.userIdOf(refund.getOrderNo());
        if (userId == null) {
            throw new IllegalStateException("退款订单不存在 orderNo=" + refund.getOrderNo());
        }
        Order order = orderMapper.selectByOrderNoForUpdate(userId, refund.getOrderNo());
        if (order == null) {
            throw new IllegalStateException("退款订单不存在 orderNo=" + refund.getOrderNo());
        }
        if (order.getStatus() == null || order.getStatus() != Order.REFUNDING) {
            throw new IllegalStateException("订单不在退款中，不能结算 orderNo=" + refund.getOrderNo()
                    + " status=" + order.getStatus());
        }

        int orderRows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, Order.REFUNDING)
                .set(Order::getStatus, Order.REFUNDED));
        if (orderRows != 1) {
            throw new IllegalStateException("订单状态变更失败 orderNo=" + refund.getOrderNo()
                    + " rows=" + orderRows);
        }

        // 多菜品：按明细逐件回补；旧单 items_json 为空时回退到 product_id/quantity。
        // 库存和订单不在一个库：订单这边提交之后再回补，失败只会少卖、不会超卖
        List<OrderItem> items = orderItemJson.resolve(order);
        inventoryService.releaseAfterCommit(order.getOrderNo(), items, "USER_REFUND");

        if (order.getUserCouponId() != null) {
            int couponRows = userCouponMapper.releaseAfterRefund(order.getOrderNo(), order.getUserId());
            if (couponRows != 1) {
                throw new IllegalStateException("优惠券回退失败 orderNo=" + refund.getOrderNo()
                        + " couponId=" + order.getUserCouponId() + " rows=" + couponRows);
            }
        }

        // 条件更新不回填实体；返回带 80 状态的快照给读模型事件
        order.setStatus(Order.REFUNDED);
        return order;
    }
}
