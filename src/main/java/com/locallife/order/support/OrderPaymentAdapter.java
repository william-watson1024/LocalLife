package com.locallife.order.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.payment.OrderPaymentPort;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.AfterSaleSubmittedEvent;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.InventoryService;
import com.locallife.order.service.OrderUserIndex;
import com.locallife.order.service.OrderVoucherService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@link OrderPaymentPort} 的 order 侧实现。
 * <p>
 * 支付/退款要改订单状态、回补库存/券、发读模型事件，这些都在 order 模块内完成；
 * payment 只依赖 common 的端口和快照，不再 import order 的实体/Mapper/Service。
 * <p>
 * 所有方法都在 payment 的支付/退款事务里同步调用，事务边界与改造前一致。
 */
@Component
@RequiredArgsConstructor
public class OrderPaymentAdapter implements OrderPaymentPort {

    private static final Logger log = LoggerFactory.getLogger(OrderPaymentAdapter.class);

    private final OrderMapper orderMapper;
    private final OrderUserIndex orderUserIndex;
    private final OrderVoucherService voucherService;
    private final InventoryService inventoryService;
    private final OrderItemJson orderItemJson;
    private final UserCouponMapper userCouponMapper;
    private final ApplicationEventPublisher events;

    @Override
    public OrderSnapshot findForPay(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getOrderNo, orderNo));
        return order == null || order.getUserId() == null || !order.getUserId().equals(userId)
                ? null : toSnapshot(order);
    }

    @Override
    public OrderSnapshot lockForPayment(String orderNo) {
        Long userId = orderUserIndex.userIdOf(orderNo);
        if (userId == null) {
            return null;
        }
        return toSnapshot(orderMapper.selectByOrderNoForUpdate(userId, orderNo));
    }

    @Override
    public PaidResult markPaid(OrderSnapshot snapshot, LocalDateTime paidAt) {
        Order order = orderMapper.selectByOrderNoForUpdate(snapshot.userId(), snapshot.orderNo());
        if (order == null) {
            return new PaidResult(false, null);
        }
        if (order.getStatus() == null || order.getStatus() != OrderStatuses.WAIT_PAY) {
            // 非待支付不再占号：迟到/重复回调不消耗核销码
            return new PaidResult(false, toSnapshot(order));
        }
        String voucherCode = voucherService.reserve(order);
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getOrderNo, order.getOrderNo())
                .eq(Order::getStatus, OrderStatuses.WAIT_PAY)
                .set(Order::getStatus, OrderStatuses.PAID)
                .set(Order::getPaidAt, paidAt)
                .set(Order::getVoucherCode, voucherCode));
        if (rows == 0) {
            // 订单没写成：尽力收回本次占的号；异常路径无法判断是否已提交，不删除
            voucherService.release(voucherCode);
            Order current = orderMapper.selectByOrderNoForUpdate(snapshot.userId(), snapshot.orderNo());
            return new PaidResult(false, toSnapshot(current));
        }

        markCouponUsed(order);
        // 条件更新不会回填实体，给读模型事件补上提交后的状态、支付时间与本次券码
        order.setStatus(OrderStatuses.PAID);
        order.setPaidAt(paidAt);
        order.setVoucherCode(voucherCode);
        events.publishEvent(MerchantOrderEvent.paid(order));
        return new PaidResult(true, null);
    }

    @Override
    public OrderSnapshot lockUserOrder(Long userId, String orderNo) {
        Order order = orderMapper.selectByOrderNoForUpdate(userId, orderNo);
        if (order == null || order.getUserId() == null || !order.getUserId().equals(userId)) {
            return null;
        }
        return toSnapshot(order);
    }

    @Override
    public boolean markRefunding(OrderSnapshot order) {
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.userId())
                .eq(Order::getId, order.id())
                .eq(Order::getStatus, OrderStatuses.PAID)
                .set(Order::getStatus, OrderStatuses.REFUNDING));
        return rows == 1;
    }

    @Override
    public void publishRefundApplied(OrderSnapshot snapshot, RefundSnapshot refund,
                                     String reasonCode, String reasonText) {
        Order order = orderMapper.selectByOrderNoForUpdate(snapshot.userId(), snapshot.orderNo());
        if (order == null) {
            throw new IllegalStateException("退款申请订单不存在 orderNo=" + snapshot.orderNo());
        }
        // 条件更新不会回填实体：给读模型事件补上 70
        order.setStatus(OrderStatuses.REFUNDING);
        // 先把两个事件都构造好再发布：refund 为空时在发布前就失败，避免只发出一个事件
        AfterSaleSubmittedEvent submittedEvent = new AfterSaleSubmittedEvent(
                snapshot.orderNo(), order.getUserId(), order.getMerchantId(),
                refund.id(), reasonCode, reasonText);
        events.publishEvent(MerchantOrderEvent.refundApplied(order, refund));
        events.publishEvent(submittedEvent);
    }

    @Override
    public OrderSnapshot lockForSettlement(String orderNo) {
        Long userId = orderUserIndex.userIdOf(orderNo);
        if (userId == null) {
            return null;
        }
        return toSnapshot(orderMapper.selectByOrderNoForUpdate(userId, orderNo));
    }

    @Override
    public void settleUserRefund(RefundSnapshot refund, String inventoryReason) {
        Order order = lockRefundingOrder(refund.orderNo());
        markOrderRefunded(order);
        restoreInventory(order, inventoryReason);
        restoreCoupon(order);

        order.setStatus(OrderStatuses.REFUNDED);
        events.publishEvent(MerchantOrderEvent.refundSettled(order, refund));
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
        if (order.getStatus() == null || order.getStatus() != OrderStatuses.REFUNDING) {
            throw new IllegalStateException("订单不在退款中，不能结算 orderNo=" + orderNo
                    + " status=" + order.getStatus());
        }
        return order;
    }

    /** 订单 70 → 80 的条件更新；影响行数不对直接抛异常回滚。 */
    private void markOrderRefunded(Order order) {
        int orderRows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, OrderStatuses.REFUNDING)
                .set(Order::getStatus, OrderStatuses.REFUNDED));
        if (orderRows != 1) {
            throw new IllegalStateException("订单状态变更失败 orderNo=" + order.getOrderNo()
                    + " rows=" + orderRows);
        }
    }

    /** 多菜品：按明细逐件回补；库存和订单不在一个库，提交后再回补。 */
    private void restoreInventory(Order order, String inventoryReason) {
        List<OrderItem> items = orderItemJson.resolve(order);
        inventoryService.releaseAfterCommit(order.getOrderNo(), items, inventoryReason);
    }

    /** 券和订单在同一个事务里，条件更新影响行数不对就回滚。 */
    private void restoreCoupon(Order order) {
        if (order.getUserCouponId() == null) {
            return;
        }
        int couponRows = userCouponMapper.releaseAfterRefund(order.getOrderNo(), order.getUserId());
        if (couponRows != 1) {
            throw new IllegalStateException("优惠券回退失败 orderNo=" + order.getOrderNo()
                    + " couponId=" + order.getUserCouponId() + " rows=" + couponRows);
        }
    }

    @Override
    public void publishRefundSettled(String orderNo, RefundSnapshot refund) {
        if (refund == null) {
            throw new NullPointerException("refund");
        }
        // 形参是权威单号；调用方没给时才回落到退款单自身的单号
        String no = orderNo == null || orderNo.isBlank() ? refund.orderNo() : orderNo;
        events.publishEvent(new MerchantOrderEvent(no, null, refund, MerchantOrderEvent.Type.REFUND_SETTLED));
    }

    /** 订单收下了，抵扣券才算真正用掉：1 已锁定 → 2 已使用。 */
    private void markCouponUsed(Order order) {
        if (userCouponMapper.markUsed(order.getOrderNo(), order.getUserId()) == 0
                && order.getUserCouponId() != null) {
            log.warn("[支付回调] 订单已支付但券没能转成已使用 orderNo={} couponId={}",
                    order.getOrderNo(), order.getUserCouponId());
        }
    }

    private static OrderSnapshot toSnapshot(Order order) {
        if (order == null) {
            return null;
        }
        return new OrderSnapshot(
                order.getId(),
                order.getUserId(),
                order.getMerchantId(),
                order.getOrderNo(),
                order.getStatus(),
                order.getPayAmount(),
                order.getUserCouponId(),
                order.getPayDeadline(),
                order.getPaidAt());
    }
}
