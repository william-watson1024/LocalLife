package com.locallife.order.readmodel;

import com.locallife.order.entity.OrderVerification;
import com.locallife.order.mapper.OrderVerificationMapper;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 挂起 AFTER_COMMIT 仍绑定的事务资源。两次独立提交，先写副本，后删待办。 */
@Component
@RequiredArgsConstructor
public class MerchantVerificationWriter {

    private final MerchantVerificationMapper mapper;
    private final OrderVerificationMapper ledger;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void apply(OrderVerification record) {
        mapper.upsert(ReadModelRows.verification(record));
        // 删除失败时允许重放。重复回调或对账修复历史数据时删除 0 行也是成功。
        ledger.acknowledge(record.getOrderNo());
    }
}
