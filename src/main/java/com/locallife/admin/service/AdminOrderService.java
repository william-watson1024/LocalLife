package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import com.locallife.order.support.OrderItemJson;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 平台运营的订单查询（只读）。
 * <p>
 * <b>数据只来自默认库的 {@code merchant_order} 读模型</b>：{@code orders} 按 user_id 分片，
 * 平台维度查全量订单会广播 64 张分片表，因此管理端列表/详情统一读写模型。
 * <p>
 * <b>覆盖范围</b>：读模型只记录已支付之后的运营订单（支付、核销、退款中、已退款），
 * 因此**待支付、已取消、已超时的订单不会出现在本列表**；按这些状态筛选只会得到空页。
 * 这些订单的权威状态仍在 {@code orders} 分片表，不在本接口范围内。
 * <p>
 * 本服务不做任何写操作：订单干预/退款仍走原有用户退款与人工退款接口。
 * 读模型由支付/核销/退款事件提交后同步写入，极端情况下可能短暂落后于权威账本。
 */
@Service
@RequiredArgsConstructor
public class AdminOrderService {

    private static final Set<Integer> ORDER_STATUSES = Set.of(
            Order.WAIT_PAY, Order.PAID, Order.CANCELLED, Order.TIMEOUT_CLOSED,
            Order.ABNORMAL, Order.VERIFIED, Order.REFUNDING, Order.REFUNDED);
    private static final Set<Integer> REFUND_STATUSES = Set.of(
            PaymentRefund.WAIT, PaymentRefund.DONE, PaymentRefund.FAILED,
            PaymentRefund.PROCESSING, PaymentRefund.MANUAL, PaymentRefund.MANUAL_DONE);
    private static final int KEYWORD_MAX_LENGTH = 64;

    private final MerchantOrderMapper merchantOrderMapper;
    private final MerchantMapper merchantMapper;
    private final UserMapper userMapper;
    private final OrderItemJson orderItemJson;

    /**
     * 列表行。商家名、用户昵称、脱敏手机号由 Service 批量回填；
     * 用户不存在（或读模型行没有 user_id）时三者中用户相关字段为 null。
     */
    public record AdminOrderRow(
            String orderNo,
            Long merchantId,
            String merchantName,
            Long userId,
            String userNickname,
            String userPhoneMasked,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            Integer orderStatus,
            Integer refundStatus,
            String refundReason,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            LocalDateTime refundedAt) {}

    /**
     * 详情：列表字段 + 金额构成 + 多菜品明细。
     * {@code items} 优先解析 {@code items_json}；旧行或坏 JSON 回退成摘要一行。
     */
    public record AdminOrderDetail(
            String orderNo,
            Long merchantId,
            String merchantName,
            Long userId,
            String userNickname,
            String userPhoneMasked,
            String productTitle,
            Integer quantity,
            BigDecimal originalAmount,
            BigDecimal discountAmount,
            BigDecimal payAmount,
            Integer orderStatus,
            Integer refundStatus,
            String refundReason,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            LocalDateTime refundedAt,
            List<OrderItem> items) {}

    /**
     * 平台订单分页。
     * <p>
     * 筛选：merchantId / status / refundStatus / keyword（orderNo 或 productTitle 模糊匹配）/
     * from、to（按 <b>paidAt</b>，日期闭区间，to 含当天）。
     * 排序：paid_at DESC、order_no DESC，同一毫秒用单号兜底，翻页不重不漏。
     *
     * @param from 支付开始日期（yyyy-MM-dd，含当天）
     * @param to   支付结束日期（yyyy-MM-dd，含当天）
     */
    public PageResult<AdminOrderRow> list(Long merchantId, Integer status, Integer refundStatus,
                                          String keyword, LocalDate from, LocalDate to,
                                          PageQuery query) {
        requireStatus(status);
        requireRefundStatus(refundStatus);
        String kw = plainKeyword(keyword);
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }

        LambdaQueryWrapper<MerchantOrder> wrapper = new LambdaQueryWrapper<MerchantOrder>()
                .eq(merchantId != null, MerchantOrder::getMerchantId, merchantId)
                .eq(status != null, MerchantOrder::getOrderStatus, status)
                .eq(refundStatus != null, MerchantOrder::getRefundStatus, refundStatus)
                .and(kw != null, w -> w.like(MerchantOrder::getOrderNo, kw)
                        .or().like(MerchantOrder::getProductTitle, kw))
                // LocalDate 的 to 是闭区间：上界取 to + 1 天 00:00 的开区间
                .ge(from != null, MerchantOrder::getPaidAt,
                        from == null ? null : from.atStartOfDay())
                .lt(to != null, MerchantOrder::getPaidAt,
                        to == null ? null : to.plusDays(1).atStartOfDay())
                .orderByDesc(MerchantOrder::getPaidAt)
                .orderByDesc(MerchantOrder::getOrderNo);

        IPage<MerchantOrder> result = merchantOrderMapper.selectPage(query.toPage(), wrapper);
        Map<Long, String> merchantNames = merchantNames(result.getRecords());
        Map<Long, User> users = users(result.getRecords());

        Page<AdminOrderRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(row -> toRow(row, merchantNames, users))
                .toList());
        return PageResult.of(out);
    }

    /**
     * 本单详情；不存在返回 NOT_FOUND。列表只覆盖已支付后的订单，详情同样只查读模型。
     */
    public AdminOrderDetail detail(String orderNo) {
        MerchantOrder row = merchantOrderMapper.selectById(orderNo);
        if (row == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        Merchant merchant = row.getMerchantId() == null
                ? null : merchantMapper.selectById(row.getMerchantId());
        User user = row.getUserId() == null ? null : userMapper.selectById(row.getUserId());

        return new AdminOrderDetail(
                row.getOrderNo(),
                row.getMerchantId(),
                merchant == null ? null : merchant.getName(),
                row.getUserId(),
                user == null ? null : user.getNickname(),
                user == null ? null : maskPhone(user.getPhone()),
                row.getProductTitle(),
                row.getQuantity(),
                row.getOriginalAmount(),
                row.getDiscountAmount(),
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
     * 明细：优先 items_json；核销补偿出来的旧行没有明细，回退成一行摘要，
     * 金额取原价（没有原价时取实付），至少让详情能展示「买了什么、几件」。
     */
    private List<OrderItem> resolveItems(MerchantOrder row) {
        List<OrderItem> items = orderItemJson.read(row.getItemsJson());
        if (!items.isEmpty()) {
            return items;
        }
        BigDecimal total = row.getOriginalAmount() != null
                ? row.getOriginalAmount() : row.getPayAmount();
        return OrderItemJson.legacy(null, row.getProductTitle(), row.getQuantity(), total);
    }

    private AdminOrderRow toRow(MerchantOrder row, Map<Long, String> merchantNames,
                                Map<Long, User> users) {
        User user = row.getUserId() == null ? null : users.get(row.getUserId());
        return new AdminOrderRow(
                row.getOrderNo(),
                row.getMerchantId(),
                merchantNames.get(row.getMerchantId()),
                row.getUserId(),
                user == null ? null : user.getNickname(),
                user == null ? null : maskPhone(user.getPhone()),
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

    /** 一次批量取商家名，避免每行回表；商家被删时名称为 null。 */
    private Map<Long, String> merchantNames(List<MerchantOrder> rows) {
        Set<Long> ids = rows.stream()
                .map(MerchantOrder::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }

    /** 一次批量取用户，避免每行回表；用户不存在时详情/列表对应用户字段为 null。 */
    private Map<Long, User> users(List<MerchantOrder> rows) {
        Set<Long> ids = rows.stream()
                .map(MerchantOrder::getUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(User::getId, user -> user, (a, b) -> a));
    }

    /** 手机号脱敏：138****8000；空值/异常长度返回 ***（与 UserService 保持一致）。 */
    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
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
