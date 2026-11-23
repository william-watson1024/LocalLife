package com.locallife.order.event;

import com.locallife.order.entity.OrderVerification;

/**
 * 核销完成事件：事务提交之后，用快照去更新商家读模型。
 * <p>
 * 只在核销事务里发布，监听器用 AFTER_COMMIT 语义——事务回滚就不会有这一笔。
 */
public record VerificationCompletedEvent(OrderVerification record) {
}
