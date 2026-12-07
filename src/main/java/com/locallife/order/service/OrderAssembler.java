package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.AdminOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderItemJson;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单行组装与插库。
 * <p>
 * 「锁券之后的订单长什么样」只在这里定义：汇总字段取第一件/总数量，明细写 items_json，
 * 状态固定为待支付，并给出支付截止时间。单菜品和购物车只在明细来源上不同，
 * 组装与插库只有这一份，避免两条下单路径的字段语义漂移。
 * <p>
 * 插入后发布管理端索引事件；事件在事务提交后由监听器消费，写失败只记日志。
 */
@Service
@RequiredArgsConstructor
public class OrderAssembler {

    private final OrderMapper orderMapper;
    private final OrderItemJson orderItemJson;
    private final ApplicationEventPublisher events;

    @Value("${order.pay-timeout-seconds:900}")
    private long payTimeoutSeconds;

    /** 组装订单行所需字段；参数多且都是订单自身的属性，收成一个规格对象。 */
    public record NewOrderSpec(
            Long userId,
            Long merchantId,
            List<OrderItem> items,
            BigDecimal originalAmount,
            BigDecimal discountAmount,
            BigDecimal payAmount,
            Long userCouponId,
            String requestId,
            String orderNo) {}

    /** 按规格组装待支付订单。 */
    public Order assemble(NewOrderSpec spec) {
        if (spec.items() == null || spec.items().isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择商品");
        }
        int totalQuantity = spec.items().stream().mapToInt(OrderItem::quantity).sum();
        OrderItem first = spec.items().get(0);

        Order order = new Order();
        order.setOrderNo(spec.orderNo());
        order.setUserId(spec.userId());
        order.setMerchantId(spec.merchantId());
        order.setProductId(first.productId());
        order.setProductTitle(summary(first.productTitle(), spec.items().size(), totalQuantity));
        order.setQuantity(totalQuantity);
        order.setItemsJson(orderItemJson.write(spec.items()));
        order.setItems(spec.items());
        order.setOriginalAmount(spec.originalAmount());
        order.setDiscountAmount(spec.discountAmount());
        order.setPayAmount(spec.payAmount());
        order.setUserCouponId(spec.userCouponId());
        // 兜底：即使绕过 OrderCreateService 直接调用，也保证落库的是 canonical requestId
        CanonicalId canonicalRequestId = CanonicalIds.optional(spec.requestId(), "requestId");
        order.setRequestId(canonicalRequestId == null ? null : canonicalRequestId.value());
        order.setStatus(Order.WAIT_PAY);
        order.setPayDeadline(LocalDateTime.now().plusSeconds(payTimeoutSeconds));
        return order;
    }

    /** 插单并发布管理端索引事件；写失败只记日志，不影响下单。 */
    public Order insertAndPublish(Order order) {
        orderMapper.insert(order);
        // 事务提交后由 AdminOrderListener 写管理端全状态索引；写失败只记日志，不影响下单
        events.publishEvent(AdminOrderEvent.created(order));
        return order;
    }

    /**
     * 订单摘要标题：单菜品保留原标题；多菜品写「首件 等 N 件」。
     * product_title 是 VARCHAR(64)，摘要超长时截断标题部分，不能把 SQL 写失败。
     */
    private static String summary(String firstTitle, int lineCount, int totalQuantity) {
        String title = firstTitle == null ? "" : firstTitle;
        if (lineCount <= 1) {
            return title;
        }
        String suffix = " 等 " + totalQuantity + " 件";
        int maxHead = 64 - suffix.length();
        if (maxHead < 0) {
            maxHead = 0;
        }
        String head = title.length() > maxHead ? title.substring(0, maxHead) : title;
        return head + suffix;
    }
}
