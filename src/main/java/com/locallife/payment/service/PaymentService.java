package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.gateway.PrepayResult;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 面向用户的支付操作：发起支付、mock 收银台确认、查询支付状态。
 * <p>
 * 真正入账的 {@link PaymentCallbackService#handle} 是单独一个 bean，
 * 这样从 mock 确认里调过去仍然走事务代理。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final List<PaymentGateway> gateways;
    private final MockPaymentGateway mockGateway;
    private final OrderMapper orderMapper;
    private final PaymentRefundMapper refundMapper;
    private final PaymentCallbackService callbackService;
    private final ApplicationEventPublisher events;

    @Value("${payment.default-channel:MOCK}")
    private String defaultChannel;

    public PrepayResult prepay(Long userId, String orderNo) {
        Order order = requireOwnOrder(userId, orderNo);
        if (order.getStatus() == null || order.getStatus() != Order.WAIT_PAY) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单当前状态不能支付");
        }
        if (order.getPayDeadline() != null && LocalDateTime.now().isAfter(order.getPayDeadline())) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已超时，请重新下单");
        }
        return gateway(defaultChannel).prepay(order);
    }

    /**
     * mock 收银台的「确认支付」：由后端伪造一条已签名的渠道回调，
     * 再走一遍真实的 {@link PaymentCallbackService#handle}。
     * 这样验签、幂等、状态分支在这里都被真实执行，不是另一条捷径。
     */
    public boolean mockConfirm(Long userId, String orderNo) {
        Order order = requireOwnOrder(userId, orderNo);
        MockPaymentGateway.SignedCallback callback = mockGateway.buildCallback(order);
        return callbackService.handle(MockPaymentGateway.CHANNEL, callback.body(), callback.headers());
    }

    public PaymentState state(Long userId, String orderNo) {
        Order order = requireOwnOrder(userId, orderNo);
        long pendingRefunds = refundMapper.selectCount(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getStatus, PaymentRefund.WAIT));
        return new PaymentState(order.getOrderNo(), order.getStatus(), order.getPaidAt(), pendingRefunds > 0);
    }

    /**
     * 运维查询：按状态分页列退款单。
     * <p>
     * 默认查 {@code 4 需人工}——这是唯一一个没人自动跟进的状态，不主动看就会一直躺着。
     * 顺序按 {@code updated_at DESC}：最近动过的排前面，人工处理时先看新变化。
     */
    public PageResult<PaymentRefund> findRefunds(Integer status, PageQuery query) {
        int target = status == null ? PaymentRefund.MANUAL : status;
        return PageResult.of(refundMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<PaymentRefund>()
                        .eq(PaymentRefund::getStatus, target)
                        .orderByDesc(PaymentRefund::getUpdatedAt)
                        .orderByDesc(PaymentRefund::getId)));
    }

    /**
     * 人工处理「需人工」退款单：把该订单下 status = 4 的记录标记成 5（已人工处理）。
     * <p>
     * 用 order_no 做条件而不是 id：{@code payment_refund} 按订单号分片，按 id 更新会广播；
     * 条件更新 + 行数校验让重复点击只有一次生效，其余落到「不在需人工状态」。
     * <p>
     * 只改状态、不碰 refunded_at：5 表示人已处理过，不代表渠道确认退款成功。
     */
    @Transactional
    public void resolveManual(String orderNo) {
        int updated = refundMapper.markManualDone(orderNo);
        if (updated == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单不存在或不在需人工状态");
        }
        // 提交后把商户侧的 refund_status 也推到 5；写失败只记日志，不影响人工处理结果
        events.publishEvent(MerchantOrderEvent.refundManualDone(orderNo));
    }

    private Order requireOwnOrder(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(Order::getOrderNo, orderNo));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return order;
    }

    private PaymentGateway gateway(String channel) {
        return gateways.stream()
                .filter(g -> g.channel().equalsIgnoreCase(channel))
                .findFirst()
                .orElseThrow(() -> new BizException(ResultCode.BIZ_ERROR, "支付渠道未配置：" + channel));
    }

    public record PaymentState(String orderNo, Integer orderStatus, LocalDateTime paidAt, boolean refundPending) {
    }
}
