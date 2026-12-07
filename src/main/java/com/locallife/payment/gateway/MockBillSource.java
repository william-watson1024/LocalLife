package com.locallife.payment.gateway;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.mapper.PaymentRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Mock 渠道账单的来源：把本地当天入账的流水镜像成渠道账单。
 * <p>
 * 这样正常情况下对账是「零差异」；差异应该由测试里手工构造的 {@link BillRow} 去触发，
 * 而不是让 mock 随机造假，否则测出来的问题分不清是逻辑错还是数据假。
 * 「让账单下载失败」的开关也留在这里，只给测试和手工演练用。
 */
@Component
@RequiredArgsConstructor
public class MockBillSource {

    private final PaymentRecordMapper recordMapper;

    /** 测试用：让账单下载直接失败 */
    private volatile boolean billFailure = false;

    public List<BillRow> downloadBill(String channel, LocalDate date) {
        if (billFailure) {
            throw new IllegalStateException("mock 渠道：账单下载失败");
        }
        LocalDateTime from = date.atStartOfDay();
        LocalDateTime to = date.plusDays(1).atStartOfDay();
        return recordMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getChannel, channel)
                        .ge(PaymentRecord::getCreatedAt, from)
                        .lt(PaymentRecord::getCreatedAt, to))
                .stream()
                .map(r -> new BillRow(r.getOrderNo(), r.getChannelTradeNo(),
                        r.getAmount(), "SUCCESS", r.getCreatedAt()))
                .toList();
    }

    /** 测试用：让账单下载失败，验证对账任务的失败分支 */
    public void setBillFailure(boolean failure) {
        this.billFailure = failure;
    }
}
