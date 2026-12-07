package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 管理端看板的「最近订单」：按 paid_at DESC、order_no DESC 取固定条数，商家名批量回填。
 * <p>
 * 只读 {@code merchant_order} 读模型，不扫按 user_id 分片的 {@code orders}。
 * 商家被删时商家名为 null，前端回退「商家 #id」。
 */
@Service
@RequiredArgsConstructor
public class AdminRecentOrderService {

    private static final int RECENT_ORDER_LIMIT = 5;

    private final MerchantOrderMapper merchantOrderMapper;
    private final MerchantNameLookup merchantNameLookup;

    /** 最近 5 笔订单；paid_at 为空的历史补偿行排在最后。LIMIT 是静态常量，不拼接外部输入。 */
    public List<AdminDashboardService.RecentOrder> recent() {
        List<MerchantOrder> rows = merchantOrderMapper.selectList(
                new LambdaQueryWrapper<MerchantOrder>()
                        .orderByDesc(MerchantOrder::getPaidAt)
                        .orderByDesc(MerchantOrder::getOrderNo)
                        .last("LIMIT " + RECENT_ORDER_LIMIT));
        Map<Long, String> names = merchantNameLookup.lookup(rows, MerchantOrder::getMerchantId);
        return rows.stream()
                .map(row -> new AdminDashboardService.RecentOrder(
                        row.getOrderNo(),
                        names.get(row.getMerchantId()),
                        row.getProductTitle(),
                        row.getPayAmount(),
                        row.getOrderStatus(),
                        row.getRefundStatus(),
                        row.getPaidAt(),
                        row.getVerifiedAt()))
                .toList();
    }
}
