package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderNoGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.function.Supplier;

/**
 * 订单落库入口：写「订单 + 券」到分片库，并在建单失败后按 requestId 找回原单。
 * <p>
 * {@link OrderPlacementService} 的事务代理完成回滚或提交异常处理后才抛到这里，
 * 补查在事务外进行；补查也失败时保留原始异常，不能将查不到结果误当作订单不存在。
 * <p>
 * 命中原单说明库存已经由更早的请求扣过，调用方要把本次多扣的退回（{@code fresh=false}）。
 * 订单号在扣库存前生成，扣库存和落单共用同一个号。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreationGateway {

    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final OrderNoGenerator orderNoGenerator;

    /** 落单结果：{@code fresh=false} 表示这单本来就存在，本次扣的库存要退回去。 */
    public record Created(Order order, boolean fresh) {}

    /** 按 requestId 查单的返回体：只给找回订单所需字段。 */
    public record OrderRef(String orderNo, Integer status, Long productId, Integer quantity,
                           BigDecimal originalAmount, BigDecimal discountAmount,
                           BigDecimal payAmount) {}

    /** 订单号在扣库存之前生成（含逻辑分片号），扣库存和落单共用同一个号。 */
    public String nextOrderNo(Long userId) {
        return orderNoGenerator.next(userId);
    }

    public Created create(PlaceOrderCommand command) {
        return createWithFallback(command.userId(), command.requestId(), command.expected(),
                () -> orderService.create(command));
    }

    public Created createCart(PlaceCartOrderCommand command) {
        return createWithFallback(command.userId(), command.requestId(), command.expected(),
                () -> orderService.createCart(command));
    }

    /**
     * 正常新建订单；建单失败后再按 requestId 找回同一请求的原单。
     * <p>
     * 补查失败时保留原始异常，并把查单失败挂成 suppressed，方便排查。
     */
    private Created createWithFallback(Long userId, String requestId,
                                       OrderService.AmountSnapshot expected, Supplier<Order> writer) {
        try {
            return new Created(writer.get(), true);
        } catch (RuntimeException e) {
            if (!StringUtils.hasText(requestId)) {
                throw e;
            }
            Order existing;
            try {
                existing = findOrderByRequest(userId, requestId);
            } catch (RuntimeException lookupFailure) {
                e.addSuppressed(lookupFailure);
                log.warn("[下单幂等] 失败后查单也失败，保留原始异常 userId={}", userId, lookupFailure);
                throw e;
            }
            if (existing != null) {
                OrderPricingService.requireExpectedAmounts(expected, existing.getOriginalAmount(),
                        existing.getDiscountAmount(), existing.getPayAmount());
                log.info("[下单幂等] 建单失败后找回原单 orderNo={}", existing.getOrderNo());
                return new Created(existing, false);
            }
            throw e;
        }
    }

    /**
     * 按幂等键查单。Agent 在“建单请求超时但可能已落库”时用它找回原单。
     * 只返回白名单字段，不带券码等敏感列。
     */
    public OrderRef findByRequest(Long userId, String requestId) {
        CanonicalId canonical = CanonicalIds.required(requestId, "requestId");
        Order order = findOrderByRequest(userId, canonical.value());
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return new OrderRef(order.getOrderNo(), order.getStatus(), order.getProductId(),
                order.getQuantity(), order.getOriginalAmount(), order.getDiscountAmount(),
                order.getPayAmount());
    }

    /** 按 (user_id, request_id) 查单；requestId 为空时返回 null。走 uk_user_request。 */
    private Order findOrderByRequest(Long userId, String requestId) {
        if (!StringUtils.hasText(requestId)) {
            return null;
        }
        return orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getRequestId, requestId));
    }
}
