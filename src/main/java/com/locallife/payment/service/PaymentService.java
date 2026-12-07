package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.OrderPaymentPort;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.MockPaymentGateway;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.gateway.PrepayResult;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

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
    private final OrderPaymentPort orderPayment;
    private final PaymentRefundMapper refundMapper;
    private final PaymentCallbackService callbackService;
    private final RefundSettlementService refundSettlementService;

    @Value("${payment.default-channel:MOCK}")
    private String defaultChannel;

    public PrepayResult prepay(Long userId, String orderNo) {
        OrderSnapshot order = requireOwnOrder(userId, orderNo);
        if (order.status() == null || order.status() != OrderStatuses.WAIT_PAY) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单当前状态不能支付");
        }
        if (order.payDeadline() != null && LocalDateTime.now().isAfter(order.payDeadline())) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已超时，请重新下单");
        }
        return gateway(defaultChannel).prepay(toPaymentOrder(order));
    }

    /**
     * mock 收银台的「确认支付」：由后端伪造一条已签名的渠道回调，
     * 再走一遍真实的 {@link PaymentCallbackService#handle}。
     * 这样验签、幂等、状态分支在这里都被真实执行，不是另一条捷径。
     */
    public boolean mockConfirm(Long userId, String orderNo) {
        OrderSnapshot order = requireOwnOrder(userId, orderNo);
        MockPaymentGateway.SignedCallback callback = mockGateway.buildCallback(toPaymentOrder(order));
        return callbackService.handle(MockPaymentGateway.CHANNEL, callback.body(), callback.headers());
    }

    public PaymentState state(Long userId, String orderNo) {
        OrderSnapshot order = requireOwnOrder(userId, orderNo);
        long pendingRefunds = refundMapper.selectCount(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getStatus, PaymentRefund.WAIT));
        return new PaymentState(order.orderNo(), order.status(), order.paidAt(), pendingRefunds > 0);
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
     * 运营确认「需人工」退款单已线下退款：委托 {@link RefundSettlementService#settleManualRefund}。
     * <p>
     * 终态语义在退款结算服务里：退款单 4 → 5 并写 refunded_at；用户退款还会把订单 70 → 80、
     * 回补库存/券，系统退款只终结退款单、不动物流。这里保留入口只是为了让管理端 controller
     * 不直接依赖结算服务。
     *
     * @throws BizException 退款单不存在/不在 4、重复点击等状态不符时
     */
    public void resolveManual(String orderNo) {
        refundSettlementService.settleManualRefund(orderNo);
    }

    private OrderSnapshot requireOwnOrder(Long userId, String orderNo) {
        OrderSnapshot order = orderPayment.findForPay(userId, orderNo);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return order;
    }

    private static PaymentOrder toPaymentOrder(OrderSnapshot order) {
        return new PaymentOrder(order.orderNo(), order.userId(), order.payAmount(), order.payDeadline());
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
