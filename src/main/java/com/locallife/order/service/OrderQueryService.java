package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderItemJson;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户订单读视图：我的订单、订单详情、到店券。
 * <p>
 * 只做查询与字段回填（退款状态、明细），不改变任何业务状态；写路径见 {@link OrderService}。
 * 查询条件里的归属校验（order.user_id = 当前用户）仍在这里完成，不存在与不是本人统一 404。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderQueryService {

    /** 这些状态在查看券码时必须给出可读的业务错误，而不是笼统的「不支持」。 */
    private static final Map<Integer, String> VOUCHER_STATUS_ERRORS = Map.of(
            Order.WAIT_PAY, "订单未支付",
            Order.CANCELLED, "订单已取消",
            Order.TIMEOUT_CLOSED, "订单已超时",
            Order.ABNORMAL, "订单异常",
            Order.REFUNDING, "订单退款中，券码已失效",
            Order.REFUNDED, "订单已退款");

    private final OrderMapper orderMapper;
    private final MerchantMapper merchantMapper;
    private final PaymentRefundMapper refundMapper;
    private final OrderItemJson orderItemJson;

    public PageResult<Order> myOrders(Long userId, Integer status, PageQuery query) {
        Page<Order> page = orderMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(status != null, Order::getStatus, status)
                        // id 兜住同一毫秒创建的订单，翻页不重不漏
                        .orderByDesc(Order::getCreatedAt)
                        .orderByDesc(Order::getId));
        // 只给当前页补退款字段：原先是在整表结果上补，分页后没必要也没法一次拿全
        fillRefundStates(page.getRecords());
        fillItems(page.getRecords());
        return PageResult.of(page);
    }

    public Order detail(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getOrderNo, orderNo));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        fillRefundState(order, findUserRefund(orderNo));
        return withItems(order);
    }

    /** 回填解析后的明细；旧单 items_json 为空时回退到 product_id/product_title/quantity。 */
    public Order withItems(Order order) {
        if (order != null) {
            order.setItems(orderItemJson.resolve(order));
        }
        return order;
    }

    /**
     * 到店券。只认本人订单，状态不再是「已支付」时给出可读的业务错误。
     * <p>
     * 历史单可能没有券码（券码是后加的能力），这里如实返回 null 并留一条 warn，
     * 不回填、不伪造——前端会提示刷新重试，演示用新单即可。
     */
    public OrderService.Voucher voucher(Long userId, String orderNo) {
        Order order = detail(userId, orderNo);
        requireVoucherViewable(order.getStatus());

        Merchant merchant = merchantMapper.selectById(order.getMerchantId());
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        if (!StringUtils.hasText(order.getVoucherCode())) {
            log.warn("[到店券] 已支付订单缺少券码 orderNo={}", orderNo);
        }
        return toVoucher(order, merchant);
    }

    private void requireVoucherViewable(Integer status) {
        String message = VOUCHER_STATUS_ERRORS.get(status == null ? 0 : status);
        if (message != null) {
            throw new BizException(ResultCode.BIZ_ERROR, message);
        }
        // 已核销的券仍要能看：用户到店用完，回来查记录、给店员看核销时间都靠它
        if (status == null || (status != Order.PAID && status != Order.VERIFIED)) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态不支持查看券码");
        }
    }

    private OrderService.Voucher toVoucher(Order order, Merchant merchant) {
        return new OrderService.Voucher(
                order.getOrderNo(),
                StringUtils.hasText(order.getVoucherCode()) ? order.getVoucherCode() : null,
                order.getStatus(),
                order.getPaidAt(),
                order.getVerifiedAt(),
                order.getProductTitle(),
                order.getQuantity(),
                order.getPayAmount(),
                merchant.getId(),
                merchant.getName(),
                merchant.getAddress(),
                merchant.getPhone(),
                merchant.getBusinessHours(),
                OrderService.VOUCHER_USAGE_NOTE);
    }

    private void fillItems(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return;
        }
        for (Order order : orders) {
            order.setItems(orderItemJson.resolve(order));
        }
    }

    /** 列表一次批量取退款状态，避免每张订单各查一次。 */
    private void fillRefundStates(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return;
        }
        List<String> orderNos = orders.stream().map(Order::getOrderNo).toList();
        List<PaymentRefund> refunds = refundMapper.selectList(new LambdaQueryWrapper<PaymentRefund>()
                .in(PaymentRefund::getOrderNo, orderNos)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId));
        Map<String, PaymentRefund> latestByOrder = new HashMap<>();
        for (PaymentRefund refund : refunds) {
            latestByOrder.putIfAbsent(refund.getOrderNo(), refund);
        }
        for (Order order : orders) {
            fillRefundState(order, latestByOrder.get(order.getOrderNo()));
        }
    }

    private void fillRefundState(Order order, PaymentRefund refund) {
        if (order == null || refund == null) {
            return;
        }
        order.setRefundStatus(refund.getStatus());
        order.setRefundReason(refund.getReason());
        order.setRefundedAt(refund.getRefundedAt());
        order.setRefundLastError(refund.getLastError());
    }

    private PaymentRefund findUserRefund(String orderNo) {
        return refundMapper.selectOne(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId)
                .last("LIMIT 1"));
    }
}
