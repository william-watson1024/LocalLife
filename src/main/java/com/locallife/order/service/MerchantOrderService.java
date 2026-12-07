package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.support.OrderItemJson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 商家订单/售后查询。
 * <p>
 * 只读 {@code merchant_order} 读模型：{@code orders} 按 user_id 分片，按 merchant_id 查账本
 * 会广播 64 张分片表；这份副本按 merchant_id 组织，列表和详情都是单表点查。
 * <p>
 * 这里只提供查看，不做商家侧退款审批——退款仍由用户申请、系统自动执行。
 */
@Service
@RequiredArgsConstructor
public class MerchantOrderService {

    private static final Set<Integer> ORDER_STATUSES = Set.of(10, 20, 30, 40, 50, 60, 70, 80);
    private static final Set<Integer> REFUND_STATUSES = Set.of(0, 1, 2, 3, 4, 5);
    private static final int KEYWORD_MAX_LENGTH = 64;

    private final MerchantOrderMapper merchantOrderMapper;
    private final OrderItemJson orderItemJson;

    /** 列表行：只带商户展示需要的字段，不返回 user_id 等内部标识。 */
    public record OrderRow(
            String orderNo,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            Integer orderStatus,
            Integer refundStatus,
            String refundReason,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            LocalDateTime refundedAt,
            LocalDateTime createdAt) {}

    /** 详情比列表多原价/优惠，供抽屉展示金额构成；items 为多菜品明细。 */
    public record OrderDetail(
            String orderNo,
            String productTitle,
            Integer quantity,
            BigDecimal originalAmount,
            BigDecimal discountAmount,
            BigDecimal payAmount,
            Integer orderStatus,
            Integer refundStatus,
            String refundReason,
            LocalDateTime createdAt,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            LocalDateTime refundedAt,
            List<OrderItem> items) {}

    /** 商家订单列表的筛选条件；分页对象随条件一起传，Service 不再逐个接参数。 */
    public record OrderListQuery(
            Integer status,
            Integer refundStatus,
            boolean afterSales,
            String keyword,
            PageQuery page) {}

    /**
     * 商家订单分页。
     *
     * @param query 筛选条件；afterSales=true 时只返回 refund_status 非空的行（售后列表），
     *              refundStatus 是具体退款状态，和 afterSales 可叠加，keyword 匹配订单号或套餐名
     */
    public PageResult<OrderRow> list(Long merchantId, OrderListQuery query) {
        requireStatus(query.status());
        requireRefundStatus(query.refundStatus());
        String kw = plainKeyword(query.keyword());

        LambdaQueryWrapper<MerchantOrder> wrapper = new LambdaQueryWrapper<MerchantOrder>()
                .eq(MerchantOrder::getMerchantId, merchantId)
                .eq(query.status() != null, MerchantOrder::getOrderStatus, query.status())
                .eq(query.refundStatus() != null, MerchantOrder::getRefundStatus, query.refundStatus())
                .isNotNull(query.afterSales(), MerchantOrder::getRefundStatus)
                .and(kw != null, w -> w.like(MerchantOrder::getOrderNo, kw)
                        .or().like(MerchantOrder::getProductTitle, kw))
                // paid_at 为空的历史补偿行会排在最后；订单号兜住同一毫秒，翻页不重不漏
                .orderByDesc(MerchantOrder::getPaidAt)
                .orderByDesc(MerchantOrder::getOrderNo);

        Page<MerchantOrder> page = query.page().toPage();
        IPage<MerchantOrder> result = merchantOrderMapper.selectPage(page, wrapper);

        Page<OrderRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(this::toRow).toList());
        return PageResult.of(out);
    }

    /** 本店订单详情；不存在与不是本店统一 NOT_FOUND，不泄露别家订单是否存在。 */
    public OrderDetail detail(Long merchantId, String orderNo) {
        MerchantOrder row = merchantOrderMapper.selectOne(new LambdaQueryWrapper<MerchantOrder>()
                .eq(MerchantOrder::getMerchantId, merchantId)
                .eq(MerchantOrder::getOrderNo, orderNo));
        if (row == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return new OrderDetail(
                row.getOrderNo(),
                row.getProductTitle(),
                row.getQuantity(),
                row.getOriginalAmount(),
                row.getDiscountAmount(),
                row.getPayAmount(),
                row.getOrderStatus(),
                row.getRefundStatus(),
                row.getRefundReason(),
                row.getCreatedAt(),
                row.getPaidAt(),
                row.getVerifiedAt(),
                row.getRefundedAt(),
                resolveItems(row));
    }

    /**
     * 商家侧明细：优先 items_json；核销补偿出来的旧行没有明细，回退成一行摘要，
     * 金额取原价（没有原价时取实付），至少让详情页能展示「买了什么、几件」。
     */
    private List<OrderItem> resolveItems(MerchantOrder row) {
        List<OrderItem> items = orderItemJson.read(row.getItemsJson());
        if (!items.isEmpty()) {
            return items;
        }
        BigDecimal total = row.getOriginalAmount() != null ? row.getOriginalAmount() : row.getPayAmount();
        return OrderItemJson.legacy(null, row.getProductTitle(), row.getQuantity(), total);
    }

    private OrderRow toRow(MerchantOrder row) {
        return new OrderRow(
                row.getOrderNo(),
                row.getProductTitle(),
                row.getQuantity(),
                row.getPayAmount(),
                row.getOrderStatus(),
                row.getRefundStatus(),
                row.getRefundReason(),
                row.getPaidAt(),
                row.getVerifiedAt(),
                row.getRefundedAt(),
                row.getCreatedAt());
    }

    private void requireStatus(Integer status) {
        if (status != null && !ORDER_STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单状态不正确");
        }
    }

    private void requireRefundStatus(Integer refundStatus) {
        if (refundStatus != null && !REFUND_STATUSES.contains(refundStatus)) {
            throw new BizException(ResultCode.PARAM_ERROR, "退款状态不正确");
        }
    }

    private String plainKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
