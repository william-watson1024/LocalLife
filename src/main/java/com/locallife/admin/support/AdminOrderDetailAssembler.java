package com.locallife.admin.support;

import com.locallife.admin.service.AdminOrderService.AdminOrderDetail;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.order.support.OrderItemJson;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * 管理端订单详情的装配：在索引行基础上补商家名、用户昵称/脱敏手机号与菜品明细。
 * <p>
 * 索引不存原价/优惠：{@code originalAmount}、{@code discountAmount} 固定返回 null（前端显示 —），
 * 避免把实付金额伪装成原价。{@code items} 优先解析 {@code items_json}，旧行或坏 JSON
 * 回退成摘要一行。只做投影，不碰查询条件。
 */
@Component
@RequiredArgsConstructor
public class AdminOrderDetailAssembler {

    private final MerchantMapper merchantMapper;
    private final UserMapper userMapper;
    private final OrderItemJson orderItemJson;

    /** 索引行 → 详情；调用方已保证行不为 null。 */
    public AdminOrderDetail assemble(AdminOrderIndex row) {
        Merchant merchant = row.getMerchantId() == null
                ? null : merchantMapper.selectById(row.getMerchantId());
        User user = row.getUserId() == null ? null : userMapper.selectById(row.getUserId());

        return new AdminOrderDetail(
                row.getOrderNo(),
                row.getMerchantId(),
                merchant == null ? null : merchant.getName(),
                row.getUserId(),
                user == null ? null : user.getNickname(),
                user == null ? null : AdminPhoneMask.of(user.getPhone()),
                row.getProductTitle(),
                row.getQuantity(),
                // 索引不存原价/优惠：返回 null 让前端显示「—」，不拿实付冒充原价
                null,
                null,
                row.getPayAmount(),
                row.getOrderStatus(),
                row.getRefundStatus(),
                row.getRefundReason(),
                row.getPaidAt(),
                row.getVerifiedAt(),
                row.getRefundedAt(),
                resolveItems(row));
    }

    /**
     * 明细：优先 items_json；核销补偿/历史行没有明细时回退成一行摘要。
     * 索引没有原价，摘要金额取实付金额，至少让详情能展示「买了什么、几件」。
     */
    private List<OrderItem> resolveItems(AdminOrderIndex row) {
        List<OrderItem> items = orderItemJson.read(row.getItemsJson());
        if (!items.isEmpty()) {
            return items;
        }
        BigDecimal total = row.getPayAmount() == null ? BigDecimal.ZERO : row.getPayAmount();
        return OrderItemJson.legacy(null, row.getProductTitle(), row.getQuantity(), total);
    }
}
