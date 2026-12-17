package com.locallife.order.event;

import com.locallife.order.readmodel.MerchantVerificationWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 核销提交后，把这一笔写进商家读模型。
 * <p>
 * 用 AFTER_COMMIT 而不是 MQ：核销完店员立刻刷新列表，必须能看到这一行（读己之写）。
 * 同线程执行，所以响应返回前已经写完；写入失败也**绝不能**外抛——
 * 事务已经提交，抛出去会把一次成功的核销变成 500，这里保留待办、交给后台重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VerificationCompletedListener {

    private final MerchantVerificationWriter writer;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCompleted(VerificationCompletedEvent event) {
        String orderNo = event.record().getOrderNo();
        try {
            writer.apply(event.record());
        } catch (Exception e) {
            log.error("[核销读模型] 写入失败 orderNo={}，待后台重试", orderNo, e);
        }
    }
}
