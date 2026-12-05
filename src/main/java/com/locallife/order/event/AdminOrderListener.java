package com.locallife.order.event;

import com.locallife.order.readmodel.AdminOrderIndexWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 业务事务提交后，把订单状态同步到管理端全状态索引 {@code admin_order_index}。
 * <p>
 * 覆盖两类事件：
 * <ul>
 *   <li>{@link AdminOrderEvent}：下单成功（10）、取消/超时关单（30/40）；</li>
 *   <li>{@link MerchantOrderEvent}：支付（20）、核销（60）、退款申请（70）、退款结算（80）、
 *       人工退款终态（退款状态 5）。和商家读模型监听器监听同一条事件，互不依赖。</li>
 * </ul>
 * <p>
 * 用 AFTER_COMMIT 而不是在同一事务里跨库直写默认库：分片库的事务提交前一切未知，
 * 回滚了索引却已落库就永远对不上；事务提交后才写，失败最多是索引落后，不影响账本。
 * <p>
 * 写入失败**绝不能**外抛：事务已经提交，抛出去会把一次成功的下单/支付/核销/退款变成 500。
 * 这里只记日志；已支付之后的索引可以从 {@code merchant_order} 回填，
 * 待支付/取消/超时的行需要从 orders 分片重建（见迁移 030 说明）。
 * <p>
 * {@code fallbackExecution = true} 兜住没有事务的调用（例如运营人工处理退款单）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminOrderListener {

    private final AdminOrderIndexWriter writer;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAdminOrder(AdminOrderEvent event) {
        try {
            writer.apply(event);
        } catch (Exception e) {
            log.error("[管理端订单索引] 写入失败 orderNo={} type={}，不影响主流程",
                    event.orderNo(), event.type(), e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMerchantOrder(MerchantOrderEvent event) {
        try {
            writer.apply(event);
        } catch (Exception e) {
            log.error("[管理端订单索引] 写入失败 orderNo={} type={}，不影响主流程",
                    event.orderNo(), event.type(), e);
        }
    }
}
