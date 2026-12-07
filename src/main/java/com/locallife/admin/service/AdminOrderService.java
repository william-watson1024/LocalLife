package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.admin.support.AdminOrderDetailAssembler;
import com.locallife.admin.support.AdminOrderRowAssembler;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.support.SearchKeyword;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.order.readmodel.AdminOrderIndexMapper;
import com.locallife.order.support.OrderQueryStatuses;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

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
 * 本服务只负责查询编排（筛选条件、排序、分页）与参数校验；列表行、详情的展示投影分别在
 * {@link AdminOrderRowAssembler} / {@link AdminOrderDetailAssembler}，不在这里逐行回表。
 * 不做任何写操作：订单干预/退款仍走原有用户退款与人工退款接口。
 * <p>
 * 索引由下单/关单/支付/核销/退款事件提交后同步写入，极端情况下可能短暂落后于权威账本。
 */
@Service
@RequiredArgsConstructor
public class AdminOrderService {

    private final AdminOrderIndexMapper adminOrderIndexMapper;
    private final AdminOrderRowAssembler rowAssembler;
    private final AdminOrderDetailAssembler detailAssembler;

    /**
     * 列表行。商家名、用户昵称、脱敏手机号由装配器批量回填；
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
        OrderQueryStatuses.requireOrderStatus(query.status());
        OrderQueryStatuses.requireRefundStatus(query.refundStatus());
        String kw = SearchKeyword.normalize(query.keyword());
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

        return rowAssembler.assemble(adminOrderIndexMapper.selectPage(page.toPage(), wrapper));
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
        return detailAssembler.assemble(row);
    }
}
