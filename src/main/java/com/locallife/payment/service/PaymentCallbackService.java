package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.service.OrderUserIndex;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.gateway.CallbackMessage;
import com.locallife.payment.gateway.PaymentGateway;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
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

    /** 券码全局占位的 key 前缀。 */
    private static final String VOUCHER_KEY_PREFIX = "pay:voucher:";
    private static final SecureRandom VOUCHER_RANDOM = new SecureRandom();
    /** 券码全局占位的保留时间：订单生命周期的上限，过期后重复占位无意义。 */
    private static final Duration VOUCHER_TTL = Duration.ofDays(7);

    private final List<PaymentGateway> gateways;
    private final OrderMapper orderMapper;
    private final PaymentRecordMapper recordMapper;
    private final PaymentRefundMapper refundMapper;
    private final UserCouponMapper userCouponMapper;
    private final StringRedisTemplate redis;
    private final OrderUserIndex orderUserIndex;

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
        // 回调只有单号，先用订单索引换出分片键 user_id，再按 (user_id, order_no) 锁行。
        Long userId = orderUserIndex.userIdOf(msg.orderNo());
        if (userId == null) {
            // 再重试一万次也不会变出这张单，回成功 + 报警
            log.error("[支付回调] 订单不存在 orderNo={} channel={} tradeNo={}",
                    msg.orderNo(), channel, msg.channelTradeNo());
            return true;
        }
        Order order = orderMapper.selectByOrderNoForUpdate(userId, msg.orderNo());
        if (order == null) {
            log.error("[支付回调] 订单不存在 orderNo={} channel={} tradeNo={}",
                    msg.orderNo(), channel, msg.channelTradeNo());
            return true;
        }

        // 重复通知的判定交给 uk_channel_trade：同一渠道单号只会落到同一张订单的同一个分片，
        // 分片内的唯一键足够；先查一次反而会在分片后变成 64 次广播。
        // （跨分片重复不可能发生：一个渠道流水号只对应一笔订单。）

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
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getOrderNo, order.getOrderNo())
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, Order.PAID)
                .set(Order::getPaidAt, paidAt)
                .set(Order::getVoucherCode, voucherCode));

        if (rows == 0) {
            // 钱到了，订单却已经不能收货了（用户取消 / 超时关单 / 已经付过）
            handleNotPayable(order.getOrderNo(), record);
        } else if (userCouponMapper.markUsed(order.getOrderNo(), order.getUserId()) == 0
                && order.getUserCouponId() != null) {
            // 订单收下了，抵扣券才算真正用掉：1 已锁定 → 2 已使用。
            // 和改订单同一个事务，不会留下「订单已支付、券还锁着」的半截状态。
            // 返回 0 又确实带了券，说明券不在锁定态（被别的东西改过），值得留一条痕迹。
            log.warn("[支付回调] 订单已支付但券没能转成已使用 orderNo={} couponId={}",
                    order.getOrderNo(), order.getUserCouponId());
        }
        return true;
    }

    /**
     * 生成 8 位券码。
     * <p>
     * 分片后 {@code uk_voucher_code} 变成「分片内唯一」，全局唯一改由 Redis {@code SETNX} 抢：
     * 抢到才算这个码归我，不必知道另外 63 张表里有没有同码。
     * Redis 不可用时退回「数据库查重」——分片后会广播 64 次，但只是降级路径，
     * 正确性不降、只是慢，比让支付回调直接失败强。
     */
    private String nextVoucherCode() {
        for (int i = 0; i < 5; i++) {
            String code = String.format("%08d", 10_000_000 + VOUCHER_RANDOM.nextInt(90_000_000));
            try {
                Boolean first = redis.opsForValue()
                        .setIfAbsent(VOUCHER_KEY_PREFIX + code, "1", VOUCHER_TTL);
                if (Boolean.TRUE.equals(first)) {
                    return code;
                }
            } catch (RuntimeException e) {
                log.warn("[支付回调] 券码全局占位不可用，退回数据库查重", e);
                if (notInDatabase(code)) {
                    return code;
                }
            }
        }
        throw new IllegalStateException("生成券码失败");
    }

    private boolean notInDatabase(String code) {
        Long count = orderMapper.selectCount(
                new LambdaQueryWrapper<Order>().eq(Order::getVoucherCode, code));
        return count == null || count == 0;
    }

    private void handleNotPayable(String orderNo, PaymentRecord record) {
        // 同样必须加锁读：这里是要「根据当前状态决定退款原因」，
        // 读到旧快照就会走进 else 分支，退款单直接漏建。
        Long userId = orderUserIndex.userIdOf(orderNo);
        if (userId == null) {
            return;
        }
        Order current = orderMapper.selectByOrderNoForUpdate(userId, orderNo);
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
}
