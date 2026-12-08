package com.locallife.admin.support;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.admin.service.AdminOrderService.AdminOrderRow;
import com.locallife.common.api.PageResult;
import com.locallife.common.support.PageResults;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.user.entity.User;
import com.locallife.user.support.UserLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 管理端订单列表行的装配：商家名、用户昵称、脱敏手机号按当页行批量回填。
 * <p>
 * 只做「索引行 → 列表行」的投影，不碰筛选条件与分页；详情（金额构成 + 菜品明细）由
 * {@link AdminOrderDetailAssembler} 负责。用户不存在（或索引行没有 user_id）时
 * 用户相关字段为 null。
 */
@Component
@RequiredArgsConstructor
public class AdminOrderRowAssembler {

    private final MerchantNameLookup merchantNameLookup;
    private final UserLookup userLookup;

    /** 保留分页信息，把当页索引行映射成列表行。 */
    public PageResult<AdminOrderRow> assemble(IPage<AdminOrderIndex> page) {
        List<AdminOrderIndex> rows = page.getRecords();
        Map<Long, String> merchantNames =
                merchantNameLookup.lookup(rows, AdminOrderIndex::getMerchantId);
        Map<Long, User> users = userLookup.byIds(rows, AdminOrderIndex::getUserId);
        return PageResults.map(page, row -> toRow(row, merchantNames, users));
    }

    private AdminOrderRow toRow(AdminOrderIndex row, Map<Long, String> merchantNames,
                                Map<Long, User> users) {
        User user = row.getUserId() == null ? null : users.get(row.getUserId());
        String merchantName = row.getMerchantId() == null
                ? null : merchantNames.get(row.getMerchantId());
        return new AdminOrderRow(
                row.getOrderNo(),
                row.getMerchantId(),
                merchantName,
                row.getUserId(),
                user == null ? null : user.getNickname(),
                user == null ? null : AdminPhoneMask.of(user.getPhone()),
                row.getProductTitle(),
                row.getQuantity(),
                row.getPayAmount(),
                row.getOrderStatus(),
                row.getRefundStatus(),
                row.getRefundReason(),
                row.getPaidAt(),
                row.getVerifiedAt(),
                row.getRefundedAt());
    }
}
