package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.OrderUserIndex;
import com.locallife.order.service.OrderVoucherService;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.CallbackMessage;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 回调入账。
 * <p>
 * 分开成独立的 bean 是为了让 {@code @Transactional} 真的生效——
 * 如果把 handle 写在 PaymentService 里、再被 mockConfirm 自调用，事务代理会被绕过。
 * <p>
 * 处理顺序：验签 → 找单 → 幂等 → 金额 → 记流水 → 改订单 →（改不动就记退款）。
 * 先记流水再改订单，是因为「这笔钱进没进过账」由流水唯一键判断，
 * 订单状态只回答「这张单还能不能收货」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentCallbackService {

    private final List<PaymentGateway> gateways;
    private final OrderMapper orderMapper;
    private final PaymentRecordMapper recordMapper;
    private final PaymentRefundMapper refundMapper;
    private final UserCouponMapper userCouponMapper;
    private final OrderUserIndex orderUserIndex;
    private final OrderVoucherService voucherService;
    private final ApplicationEventPublisher events;

    /**
     * @return true 表示可以让渠道停止重试；false 表示让它稍后再发（验签失败、系统异常）
     */
    @Transactional
    public boolean handle(String channel, String body, Map<String, String> headers) {
        PaymentGateway gateway = gatewayFor(channel);
        if (gateway == null) {
            log.warn("[支付回调] 未知渠道 channel={}", channel);
            return false;
        }

        CallbackMessage msg = verifyAndParse(gateway, channel, body, headers);
        if (msg == null) {
            return false;
        }

        Order order = lockOrderForUpdate(msg, channel);
        if (order == null) {
            return true;
        }

        if (amountMismatch(order, msg)) {
            recordAbnormalPayment(order, channel, msg);
            return true;
        }

        PaymentRecord record = buildRecord(order, channel, msg, PaymentRecord.STATUS_OK);
        if (!insertPaymentRecord(record)) {
            return true;
        }

        if (!Integer.valueOf(Order.WAIT_PAY).equals(order.getStatus())) {
            handleNotPayable(order, record);
            return true;
        }

        markOrderPaid(order, record, msg);
        return true;
    }

    private PaymentGateway gatewayFor(String channel) {
        return gateways.stream()
                .filter(g -> g.channel().equalsIgnoreCase(channel))
                .findFirst()
                .orElse(null);
    }

    /** 验签失败按「渠道可重试」处理：返回 null 让调用方回失败，而不是抛给渠道。 */
    private CallbackMessage verifyAndParse(PaymentGateway gateway, String channel,
                                           String body, Map<String, String> headers) {
        try {
            return gateway.parseAndVerify(body, headers);
        } catch (RuntimeException e) {
            // 可能是我们密钥配错，也可能有人在伪造。重试有意义，所以回失败
            log.warn("[支付回调] 验签或解析失败 channel={} reason={}", channel, e.getMessage());
            return null;
        }
    }

    /**
     * 加锁读订单：不能普通 SELECT。RR 隔离级别下普通 SELECT 读快照，
     * 会和后面 UPDATE 看到的最新状态不一致，退款分支会被漏掉（见 OrderMapper 注释）。
     * 回调只有单号，先用订单索引换出分片键 user_id，再按 (user_id, order_no) 锁行。
     * 索引里查不到用户时分片键都没有，重试一万次也不会变出这张单，记日志后返回 null。
     */
    private Order lockOrderForUpdate(CallbackMessage msg, String channel) {
        Long userId = orderUserIndex.userIdOf(msg.orderNo());
        Order order = userId == null ? null : orderMapper.selectByOrderNoForUpdate(userId, msg.orderNo());
        if (order == null) {
            log.error("[支付回调] 订单不存在 orderNo={} channel={} tradeNo={}",
                    msg.orderNo(), channel, msg.channelTradeNo());
        }
        return order;
    }

    private boolean amountMismatch(Order order, CallbackMessage msg) {
        return msg.amount() == null || order.getPayAmount() == null
                || order.getPayAmount().compareTo(msg.amount()) != 0;
    }

    /** 金额对不上只记异常流水，不改订单；重复通知撞唯一键时当作已记过。 */
    private void recordAbnormalPayment(Order order, String channel, CallbackMessage msg) {
        log.error("[支付回调] 金额不符，不改订单 orderNo={} 订单={} 回调={}",
                msg.orderNo(), order.getPayAmount(), msg.amount());
        try {
            recordMapper.insert(buildRecord(order, channel, msg, PaymentRecord.STATUS_ABNORMAL));
        } catch (DuplicateKeyException ignored) {
            log.info("[支付回调] 异常流水已存在 orderNo={} tradeNo={}", msg.orderNo(), msg.channelTradeNo());
        }
    }

    /**
     * 记支付流水。重复通知的判定交给 uk_channel_trade：同一渠道单号只会落到同一张订单的同一个分片，
     * 分片内的唯一键足够；先查一次反而会在分片后变成 64 次广播。
     *
     * @return false 表示并发重复通知，另一个线程刚插进去，本次什么都不用做
     */
    private boolean insertPaymentRecord(PaymentRecord record) {
        try {
            recordMapper.insert(record);
            return true;
        } catch (DuplicateKeyException e) {
            log.info("[支付回调] 并发重复通知，忽略 orderNo={} tradeNo={}",
                    record.getOrderNo(), record.getChannelTradeNo());
            return false;
        }
    }

    /** 20 待支付 → 已支付：条件更新 + 券转已使用 + 发读模型事件，全部在同一个事务里。 */
    private void markOrderPaid(Order order, PaymentRecord record, CallbackMessage msg) {
        LocalDateTime paidAt = msg.paidAt() == null ? LocalDateTime.now() : msg.paidAt();
        String voucherCode = voucherService.reserve(order);

        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getOrderNo, order.getOrderNo())
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, Order.PAID)
                .set(Order::getPaidAt, paidAt)
                .set(Order::getVoucherCode, voucherCode));

        if (rows == 0) {
            // 钱到了，订单却已经不能收货了（用户取消 / 超时关单 / 已经付过）
            Order current = orderMapper.selectByOrderNoForUpdate(order.getUserId(), order.getOrderNo());
            handleNotPayable(current, record);
            return;
        }

        markCouponUsed(order);
        // 条件更新不会回填实体，给读模型事件补上提交后的状态与支付时间。
        // AFTER_COMMIT 监听器在事务提交后写默认库，失败只记日志，不影响本次入账。
        order.setStatus(Order.PAID);
        order.setPaidAt(paidAt);
        events.publishEvent(MerchantOrderEvent.paid(order));
    }

    /** 订单收下了，抵扣券才算真正用掉：1 已锁定 → 2 已使用。 */
    private void markCouponUsed(Order order) {
        if (userCouponMapper.markUsed(order.getOrderNo(), order.getUserId()) == 0
                && order.getUserCouponId() != null) {
            // 返回 0 又确实带了券，说明券不在锁定态（被别的东西改过），值得留一条痕迹。
            log.warn("[支付回调] 订单已支付但券没能转成已使用 orderNo={} couponId={}",
                    order.getOrderNo(), order.getUserCouponId());
        }
    }

    private void handleNotPayable(Order current, PaymentRecord record) {
        if (current == null || current.getStatus() == null) {
            return;
        }
        String orderNo = current.getOrderNo();

        String reason;
        // 60 已核销、70 退款中、80 已退款都算「重复支付」：
        // 订单本身已经不能再收这笔钱，后到的流水只能退回去。
        // 漏了它们就会落进下面的 else，退款单直接不生成。
        if (current.getStatus() == Order.PAID || current.getStatus() == Order.VERIFIED
                || current.getStatus() == Order.REFUNDING || current.getStatus() == Order.REFUNDED) {
            reason = PaymentRefund.REASON_DUPLICATE_PAY;
        } else if (current.getStatus() == Order.CANCELLED || current.getStatus() == Order.TIMEOUT_CLOSED) {
            reason = PaymentRefund.REASON_ORDER_CLOSED;
        } else {
            log.warn("[支付回调] 订单状态异常，不生成退款单 orderNo={} status={}", orderNo, current.getStatus());
            return;
        }

        PaymentRefund refund = new PaymentRefund();
        refund.setOrderNo(orderNo);
        refund.setPaymentId(record.getId());
        refund.setChannel(record.getChannel());
        refund.setAmount(record.getAmount());
        refund.setReason(reason);
        refund.setStatus(PaymentRefund.WAIT);
        try {
            refundMapper.insert(refund);
            log.warn("[支付回调] 已生成待退款 orderNo={} reason={} amount={}", orderNo, reason, record.getAmount());
        } catch (DuplicateKeyException e) {
            log.info("[支付回调] 退款单已存在，忽略 orderNo={}", orderNo);
        }
    }

    private PaymentRecord buildRecord(Order order, String channel, CallbackMessage msg, int status) {
        PaymentRecord record = new PaymentRecord();
        record.setOrderNo(order.getOrderNo());
        record.setChannel(channel);
        record.setChannelTradeNo(msg.channelTradeNo());
        record.setAmount(msg.amount());
        record.setStatus(status);
        return record;
    }
}
