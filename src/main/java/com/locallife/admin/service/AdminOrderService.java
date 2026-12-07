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
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.order.readmodel.AdminOrderIndexMapper;
import com.locallife.order.support.OrderItemJson;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 平台运营的订单查询（只读）。
 * <p>
 * <b>数据只来自默认库的 {@code admin_order_index}（全状态订单索引）</b>：{@code orders} 按
 * user_id 分片，平台维度查全量订单会广播 64 张分片表，因此管理端列表/详情统一走索引单表。
 * 与商家读模型 {@code merchant_order} 不同，这里覆盖全部订单状态：
 * 10 待支付 / 20 已支付 / 30 已取消 / 40 已超时 / 50 异常 / 60 已核销 / 70 退款中 / 80 已退款。
 * <p>
 * <b>历史数据</b>：迁移 030 只从 {@code merchant_order} 回填已支付之后的订单（20/60/70/80）。
 * 迁移之前就存在的待支付、已取消、已超时订单没有索引行，查不到；新建订单从下一笔下单开始由事件写入。
 * 这些订单的权威状态仍在 {@code orders} 分片表，不在本接口范围内。
 * <p>
 * 本服务不做任何写操作：订单干预/退款仍走原有用户退款与人工退款接口。
 * 索引由下单/关单/支付/核销/退款事件提交后同步写入，极端情况下可能短暂落后于权威账本。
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

    private final AdminOrderIndexMapper adminOrderIndexMapper;
    private final MerchantMapper merchantMapper;
    private final UserMapper userMapper;
    private final OrderItemJson orderItemJson;

    /**
     * 列表行。商家名、用户昵称、脱敏手机号由 Service 批量回填；
     * 用户不存在（或索引行没有 user_id）时三者中用户相关字段为 null。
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
     * 索引不存原价/优惠：{@code originalAmount}、{@code discountAmount} 固定返回 null（前端显示 —），
     * 避免把实付金额伪装成原价。{@code items} 优先解析 {@code items_json}，
     * 旧行或坏 JSON 回退成摘要一行。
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
     * from、to（按 <b>paidAt</b>，日期闭区间，to 含当天）。待支付、已取消、已超时的订单
     * {@code paid_at} 为空，只在<b>不传</b> from/to 时出现。
     * <p>
     * 排序：paid_at DESC（MySQL 的 DESC 把 NULL 排最后，待支付/关闭单自然落到有支付时间的单之后）、
     * created_at DESC、order_no DESC；同一毫秒用单号兜底，翻页不重不漏。
     *
     * @param query 筛选条件：merchantId / status / refundStatus / keyword / from、to（按 paidAt 的日期闭区间）
     * @param page  分页参数
     */
    public PageResult<AdminOrderRow> list(AdminOrderQuery query, PageQuery page) {
        requireStatus(query.status());
        requireRefundStatus(query.refundStatus());
        String kw = plainKeyword(query.keyword());
        if (query.from() != null && query.to() != null && query.from().isAfter(query.to())) {
            throw new BizException(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }

        LambdaQueryWrapper<AdminOrderIndex> wrapper = new LambdaQueryWrapper<AdminOrderIndex>()
                .eq(query.merchantId() != null, AdminOrderIndex::getMerchantId, query.merchantId())
                .eq(query.status() != null, AdminOrderIndex::getOrderStatus, query.status())
                .eq(query.refundStatus() != null,
                        AdminOrderIndex::getRefundStatus, query.refundStatus())
                .and(kw != null, w -> w.like(AdminOrderIndex::getOrderNo, kw)
                        .or().like(AdminOrderIndex::getProductTitle, kw))
                // LocalDate 的 to 是闭区间：上界取 to + 1 天 00:00 的开区间
                .ge(query.from() != null, AdminOrderIndex::getPaidAt,
                        query.from() == null ? null : query.from().atStartOfDay())
                .lt(query.to() != null, AdminOrderIndex::getPaidAt,
                        query.to() == null ? null : query.to().plusDays(1).atStartOfDay())
                // paid_at DESC 把 NULL 排最后；created_at/order_no 兜住同一时刻
                .orderByDesc(AdminOrderIndex::getPaidAt)
                .orderByDesc(AdminOrderIndex::getCreatedAt)
                .orderByDesc(AdminOrderIndex::getOrderNo);

        IPage<AdminOrderIndex> result = adminOrderIndexMapper.selectPage(page.toPage(), wrapper);
        Map<Long, String> merchantNames = merchantNames(result.getRecords());
        Map<Long, User> users = users(result.getRecords());

        Page<AdminOrderRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(row -> toRow(row, merchantNames, users))
                .toList());
        return PageResult.of(out);
    }

    /**
     * 本单详情；索引不存在返回 NOT_FOUND。索引覆盖全部状态，因此待支付/取消/超时也能查详情。
     * 原价与优惠索引不存，返回 null；明细优先 {@code items_json}，为空回退摘要。
     */
    public AdminOrderDetail detail(String orderNo) {
        AdminOrderIndex row = adminOrderIndexMapper.selectById(orderNo);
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

    private AdminOrderRow toRow(AdminOrderIndex row, Map<Long, String> merchantNames,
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
    private Map<Long, String> merchantNames(List<AdminOrderIndex> rows) {
        Set<Long> ids = rows.stream()
                .map(AdminOrderIndex::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }

    /** 一次批量取用户，避免每行回表；用户不存在时详情/列表对应用户字段为 null。 */
    private Map<Long, User> users(List<AdminOrderIndex> rows) {
        Set<Long> ids = rows.stream()
                .map(AdminOrderIndex::getUserId)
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
