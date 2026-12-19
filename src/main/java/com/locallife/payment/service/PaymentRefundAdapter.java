package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.payment.PaymentRefundQuery;
import com.locallife.common.payment.RefundApplication;
import com.locallife.common.payment.RefundPreview;
import com.locallife.common.payment.RefundSnapshot;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link PaymentRefundQuery} / {@link RefundApplication} 的 payment 侧实现。
 * <p>
 * 退款单仍留在 payment；order 只通过端口拿快照或发起申请，不再直接依赖 payment 的实体和 Mapper。
 */
@Component
@RequiredArgsConstructor
public class PaymentRefundAdapter implements PaymentRefundQuery, RefundApplication {

    private final PaymentRefundMapper refundMapper;
    private final UserRefundService userRefundService;

    @Override
    public RefundPreview preview(Long userId, String orderNo) {
        return userRefundService.preview(userId, orderNo);
    }

    @Override
    public RefundSnapshot latestUserRefund(String orderNo) {
        return toSnapshot(refundMapper.selectLatestUserRefund(orderNo));
    }

    @Override
    public Map<String, RefundSnapshot> latestUserRefunds(Collection<String> orderNos) {
        if (orderNos == null || orderNos.isEmpty()) {
            return Map.of();
        }
        List<PaymentRefund> refunds = refundMapper.selectList(new LambdaQueryWrapper<PaymentRefund>()
                .in(PaymentRefund::getOrderNo, orderNos)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId));
        Map<String, RefundSnapshot> latest = new HashMap<>(orderNos.size());
        for (PaymentRefund refund : refunds) {
            latest.putIfAbsent(refund.getOrderNo(), toSnapshot(refund));
        }
        return latest;
    }

    @Override
    public RefundSnapshot apply(Long userId, String orderNo, String reasonCode, String reasonText) {
        return toSnapshot(userRefundService.apply(userId, orderNo, reasonCode, reasonText));
    }

    /** 退款单 → 订单侧快照；payment 内部发事件时也用它。 */
    public static RefundSnapshot toSnapshot(PaymentRefund refund) {
        if (refund == null) {
            return null;
        }
        return new RefundSnapshot(
                refund.getId(),
                refund.getOrderNo(),
                refund.getStatus(),
                refund.getReason(),
                refund.getAmount(),
                refund.getCreatedAt(),
                refund.getRefundedAt(),
                refund.getLastError());
    }

    /** 退款申请返回值 → 订单侧快照。 */
    public static RefundSnapshot toSnapshot(UserRefundService.RefundState state) {
        if (state == null) {
            return null;
        }
        return new RefundSnapshot(
                state.id(),
                state.orderNo(),
                state.status(),
                state.reason(),
                state.amount(),
                state.createdAt(),
                state.refundedAt(),
                state.lastError());
    }
}
