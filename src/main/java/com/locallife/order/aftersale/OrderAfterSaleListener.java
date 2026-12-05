package com.locallife.order.aftersale;

import com.locallife.order.event.AfterSaleSubmittedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 退款申请事务提交后，把用户填写的原因写进默认库的 {@code order_after_sale}。
 * <p>
 * 用 AFTER_COMMIT 而不是在同一事务里跨库直写：退款单和订单在分片库，售后原因在默认库，
 * 分片事务回滚时不能留下一条「用户说过为什么退」的记录。同线程执行，写完立刻能查到。
 * <p>
 * 写入失败**绝不能**外抛：事务已经提交，抛出去会把一次成功的退款申请变成 500。
 * 这里只记日志；售后原因丢了不影响退款主流程，用户仍可在订单详情看到退款状态。
 * <p>
 * {@code fallbackExecution = true} 兜住没有事务的调用（例如以后从运营侧补录），
 * 事件本身带齐所有字段，不依赖原实体。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderAfterSaleListener {

    private final OrderAfterSaleMapper mapper;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSubmitted(AfterSaleSubmittedEvent event) {
        try {
            OrderAfterSale row = new OrderAfterSale();
            row.setOrderNo(event.orderNo());
            row.setUserId(event.userId());
            row.setMerchantId(event.merchantId());
            row.setRefundId(event.refundId());
            row.setReasonCode(event.reasonCode() == null
                    ? OrderAfterSale.DEFAULT_REASON_CODE : event.reasonCode());
            row.setReasonText(event.reasonText());
            mapper.upsert(row);
        } catch (Exception e) {
            log.error("[用户售后] 原因写入失败 orderNo={} refundId={}，不影响退款主流程",
                    event.orderNo(), event.refundId(), e);
        }
    }
}
