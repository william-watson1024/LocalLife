package com.locallife.payment.service;

import com.locallife.common.payment.OrderPaymentPort;
import com.locallife.common.payment.OrderSnapshot;
import com.locallife.common.payment.OrderStatuses;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.CallbackMessage;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 回调入账。
 * <p>
 * 分开成独立的 bean 是为了让 {@code @Transactional} 真的生效——如果把 handle 写在
 * PaymentService 里、再被 mockConfirm 自调用，事务代理会被绕过。
 * <p>
 * 处理顺序：验签 → 找单 → 幂等 → 金额 → 记流水 → 改订单 →（改不动就记退款）。
 * 先记流水再改订单，是因为「这笔钱进没进过账」由流水唯一键判断，
 * 订单状态只回答「这张单还能不能收货」。
 * <p>
 * 订单行锁、状态机、券码/券状态和读模型事件都通过 {@link OrderPaymentPort} 交给 order；
 * payment 不 import order 的实体/Mapper/Service。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentCallbackService {

    private final List<PaymentGateway> gateways;
    private final OrderPaymentPort orderPayment;
    private final PaymentRecordMapper recordMapper;
    private final PaymentRefundMapper refundMapper;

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

        OrderSnapshot order = lockOrderForUpdate(msg, channel);
        if (order == null) {
            return true;
        }

        if (amountMismatch(order, msg)) {
            recordAbnormalPayment(order, channel, msg);
            return true;
        }

        PaymentRecord record = buildRecord(order.orderNo(), channel, msg, PaymentRecord.STATUS_OK);
        if (!insertPaymentRecord(record)) {
            return true;
        }

        if (!Integer.valueOf(OrderStatuses.WAIT_PAY).equals(order.status())) {
            handleNotPayable(order, record);
            return true;
        }

        OrderPaymentPort.PaidResult paid = orderPayment.markPaid(order, paidAt(msg));
        if (!paid.paid()) {
            handleNotPayable(paid.current(), record);
        }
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
     */
    private OrderSnapshot lockOrderForUpdate(CallbackMessage msg, String channel) {
        OrderSnapshot order = orderPayment.lockForPayment(msg.orderNo());
        if (order == null) {
            log.error("[支付回调] 订单不存在 orderNo={} channel={} tradeNo={}",
                    msg.orderNo(), channel, msg.channelTradeNo());
        }
        return order;
    }

    private boolean amountMismatch(OrderSnapshot order, CallbackMessage msg) {
        return msg.amount() == null || order.payAmount() == null
                || order.payAmount().compareTo(msg.amount()) != 0;
    }

    /** 金额对不上只记异常流水，不改订单；重复通知撞唯一键时当作已记过。 */
    private void recordAbnormalPayment(OrderSnapshot order, String channel, CallbackMessage msg) {
        log.error("[支付回调] 金额不符，不改订单 orderNo={} 订单={} 回调={}",
                msg.orderNo(), order.payAmount(), msg.amount());
        try {
            recordMapper.insert(buildRecord(order.orderNo(), channel, msg, PaymentRecord.STATUS_ABNORMAL));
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

    /**
     * 钱到了但订单已经不能收货：按订单状态生成系统退款单（重复支付/关单到账）。
     * 用户取消/超时的单，库存和券在关单时已经处理过，这里只生成退款单。
     */
    private void handleNotPayable(OrderSnapshot current, PaymentRecord record) {
        if (current == null || current.status() == null) {
            return;
        }
        String orderNo = current.orderNo();

        String reason;
        // 60 已核销、70 退款中、80 已退款都算「重复支付」：
        // 订单本身已经不能再收这笔钱，后到的流水只能退回去。
        // 漏了它们就会落进下面的 else，退款单直接不生成。
        int status = current.status();
        if (status == OrderStatuses.PAID || status == OrderStatuses.VERIFIED
                || status == OrderStatuses.REFUNDING || status == OrderStatuses.REFUNDED) {
            reason = PaymentRefund.REASON_DUPLICATE_PAY;
        } else if (status == OrderStatuses.CANCELLED || status == OrderStatuses.TIMEOUT_CLOSED) {
            reason = PaymentRefund.REASON_ORDER_CLOSED;
        } else {
            log.warn("[支付回调] 订单状态异常，不生成退款单 orderNo={} status={}", orderNo, status);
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

    private static LocalDateTime paidAt(CallbackMessage msg) {
        return msg.paidAt() == null ? LocalDateTime.now() : msg.paidAt();
    }

    private PaymentRecord buildRecord(String orderNo, String channel, CallbackMessage msg, int status) {
        PaymentRecord record = new PaymentRecord();
        record.setOrderNo(orderNo);
        record.setChannel(channel);
        record.setChannelTradeNo(msg.channelTradeNo());
        record.setAmount(msg.amount());
        record.setStatus(status);
        return record;
    }
}
