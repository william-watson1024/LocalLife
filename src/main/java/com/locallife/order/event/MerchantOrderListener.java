package com.locallife.order.event;

import com.locallife.order.readmodel.MerchantOrderWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 业务事务提交后，把支付/核销/退款同步到商家订单读模型。
 * <p>
 * 用 AFTER_COMMIT 而不是在同一事务里跨库直写默认库：分片库的事务提交前一切未知，
 * 回滚了读模型却已落库就永远对不上。同线程执行，商户刷新列表能看到刚发生的操作。
 * <p>
 * 写入失败**绝不能**外抛：事务已经提交，抛出去会把一次成功的支付/核销/退款变成 500。
 * 这里只记日志；已核销的数据由 {@code MerchantOrderSyncJob} 从 merchant_verification 补偿。
 * <p>
 * {@code fallbackExecution = true} 兜住没有事务的调用（例如运营人工处理退款单）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MerchantOrderListener {

    private final MerchantOrderWriter writer;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMerchantOrder(MerchantOrderEvent event) {
        try {
            writer.apply(event);
        } catch (Exception e) {
            log.error("[商家订单读模型] 写入失败 orderNo={} type={}，不影响主流程",
                    event.orderNo(), event.type(), e);
        }
    }
}
