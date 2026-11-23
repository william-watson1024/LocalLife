package com.locallife.order.readmodel;

import com.locallife.order.entity.OrderVerification;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 把一笔核销写进读模型。不吞异常——由调用方决定"写失败之后怎么办"：
 * 请求链路里的监听器会置脏等对账，对账任务里则让整轮失败、下轮重试。
 */
@Component
@RequiredArgsConstructor
public class MerchantVerificationWriter {

    private final MerchantVerificationMapper mapper;

    public void apply(OrderVerification record) {
        MerchantVerification row = new MerchantVerification();
        row.setOrderNo(record.getOrderNo());
        row.setMerchantId(record.getMerchantId());
        row.setStaffId(record.getStaffId());
        row.setVerifiedAt(record.getVerifiedAt());
        row.setVoucherCode(record.getVoucherCode());
        row.setProductTitle(record.getProductTitle());
        row.setQuantity(record.getQuantity());
        row.setPayAmount(record.getPayAmount());
        row.setPaidAt(record.getPaidAt());
        mapper.upsert(row);
    }
}
