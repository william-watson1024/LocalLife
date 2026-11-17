package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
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

import java.security.SecureRandom;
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

    private static final SecureRandom VOUCHER_RANDOM = new SecureRandom();

    private final List<PaymentGateway> gateways;
    private final OrderMapper orderMapper;
    private final PaymentRecordMapper recordMapper;
    private final PaymentRefundMapper refundMapper;
    private final UserCouponMapper userCouponMapper;

    /**
     * @return true 表示可以让渠道停止重试；false 表示让它稍后再发（验签失败、系统异常）
     */
    @Transactional
    public boolean handle(String channel, String body, Map<String, String> headers) {
        PaymentGateway gateway = gateways.stream()
                .filter(g -> g.channel().equalsIgnoreCase(channel))
                .findFirst()
                .orElse(null);
        if (gateway == null) {
            log.warn("[支付回调] 未知渠道 channel={}", channel);
            return false;
        }

        CallbackMessage msg;
        try {
            msg = gateway.parseAndVerify(body, headers);
        } catch (RuntimeException e) {
            // 可能是我们密钥配错，也可能有人在伪造。重试有意义，所以回失败
            log.warn("[支付回调] 验签或解析失败 channel={} reason={}", channel, e.getMessage());
            return false;
        }

        // 加锁读：不能普通 SELECT。RR 隔离级别下普通 SELECT 读快照，
        // 会和后面 UPDATE 看到的最新状态不一致，退款分支会被漏掉（见 OrderMapper 注释）。
        Order order = orderMapper.selectByOrderNoForUpdate(msg.orderNo());
        if (order == null) {
            // 再重试一万次也不会变出这张单，回成功 + 报警
            log.error("[支付回调] 订单不存在 orderNo={} channel={} tradeNo={}",
                    msg.orderNo(), channel, msg.channelTradeNo());
            return true;
        }

        if (findRecord(channel, msg.channelTradeNo()) != null) {
            log.info("[支付回调] 重复通知，忽略 orderNo={} tradeNo={}", msg.orderNo(), msg.channelTradeNo());
            return true;
        }

        if (msg.amount() == null || order.getPayAmount() == null
                || order.getPayAmount().compareTo(msg.amount()) != 0) {
            log.error("[支付回调] 金额不符，不改订单 orderNo={} 订单={} 回调={}",
                    msg.orderNo(), order.getPayAmount(), msg.amount());
            try {
                recordMapper.insert(buildRecord(order, channel, msg, PaymentRecord.STATUS_ABNORMAL));
            } catch (DuplicateKeyException ignored) {
                log.info("[支付回调] 异常流水已存在 orderNo={} tradeNo={}", msg.orderNo(), msg.channelTradeNo());
            }
            return true;
        }

        PaymentRecord record = buildRecord(order, channel, msg, PaymentRecord.STATUS_OK);
        try {
            recordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            // 并发重复通知：另一个线程刚插进去，本次什么都不用做
            log.info("[支付回调] 并发重复通知，忽略 orderNo={} tradeNo={}", msg.orderNo(), msg.channelTradeNo());
            return true;
        }

        LocalDateTime paidAt = msg.paidAt() == null ? LocalDateTime.now() : msg.paidAt();
        String voucherCode = nextVoucherCode();

        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getOrderNo, order.getOrderNo())
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, Order.PAID)
                .set(Order::getPaidAt, paidAt)
                .set(Order::getVoucherCode, voucherCode));

        if (rows == 0) {
            // 钱到了，订单却已经不能收货了（用户取消 / 超时关单 / 已经付过）
            handleNotPayable(order.getOrderNo(), record);
        } else if (userCouponMapper.markUsed(order.getOrderNo()) == 0 && order.getUserCouponId() != null) {
            // 订单收下了，抵扣券才算真正用掉：1 已锁定 → 2 已使用。
            // 和改订单同一个事务，不会留下「订单已支付、券还锁着」的半截状态。
            // 返回 0 又确实带了券，说明券不在锁定态（被别的东西改过），值得留一条痕迹。
            log.warn("[支付回调] 订单已支付但券没能转成已使用 orderNo={} couponId={}",
                    order.getOrderNo(), order.getUserCouponId());
        }
        return true;
    }

    /**
     * 生成 8 位券码。查重只是降低碰撞概率，真正的唯一性由 {@code uk_voucher_code} 兜底：
     * 极端情况下撞了就让唯一键抛异常、事务回滚，渠道重试时回调本身是幂等的。
     */
    private String nextVoucherCode() {
        for (int i = 0; i < 5; i++) {
            String code = String.format("%08d", 10_000_000 + VOUCHER_RANDOM.nextInt(90_000_000));
            Long count = orderMapper.selectCount(
                    new LambdaQueryWrapper<Order>().eq(Order::getVoucherCode, code));
            if (count == null || count == 0) {
                return code;
            }
        }
        throw new IllegalStateException("生成券码失败");
    }

    private void handleNotPayable(String orderNo, PaymentRecord record) {
        // 同样必须加锁读：这里是要「根据当前状态决定退款原因」，
        // 读到旧快照就会走进 else 分支，退款单直接漏建。
        Order current = orderMapper.selectByOrderNoForUpdate(orderNo);
        if (current == null || current.getStatus() == null) {
            return;
        }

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

    private PaymentRecord findRecord(String channel, String channelTradeNo) {
        return recordMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getChannel, channel)
                .eq(PaymentRecord::getChannelTradeNo, channelTradeNo));
    }
}
