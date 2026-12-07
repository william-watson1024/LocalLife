package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.service.OrderProductCatalog.CartOffer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 下单入口编排：幂等起手 → 用户锁与待支付上限 → 扣库存 → 事务落单 → 失败回补 → 提交后收尾。
 * <p>
 * 为什么要单独一个 bean：如果在 {@link OrderService} 里自己调自己，
 * 事务代理不生效（自调用不走代理），{@code @Transactional} 会静默失效。
 * <p>
 * 这里只表达顺序，具体能力都在协作者上：幂等在 {@link OrderIdempotencyGuard}，
 * 用户锁与待支付上限在 {@link OrderPendingGuard}，库存扣减/回补在 {@link OrderStockCoordinator}，
 * 订单写库与失败找回在 {@link OrderCreationGateway}，提交后收尾在 {@link OrderFulfillmentService}，
 * 参数校验与金额计算在 {@link OrderPricingService}。
 * <p>
 * HTTP 请求频控在 AuthInterceptor 验签后、UserGuard 查库前执行，包含幂等重试。
 * Redis 读取、认领及用户锁获取失败时，暂时拒绝新下单。已提交订单的缓存回填失败仅记录日志，
 * 处理中短租期到期后可从数据库找回原单。数据库联合唯一键继续限制重复落单。
 * 用户锁覆盖待支付计数和事务提交，持锁时由 Redisson 看门狗续期，finally 释放。
 */
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    private final OrderIdempotencyGuard idempotencyGuard;
    private final OrderPendingGuard pendingGuard;
    private final OrderStockCoordinator stockCoordinator;
    private final OrderCreationGateway creationGateway;
    private final OrderFulfillmentService fulfillment;
    private final OrderPricingService orderPricingService;

    /**
     * @param expected 用户确认时看到的金额；非空时 Service 会在落库事务里校验，
     *                 防止报价与建单之间改价。
     */
    public Order create(OrderCreateCommand command) {
        OrderIdempotencyGuard.Start start = idempotencyGuard.begin(command.userId(),
                command.requestId(), command.expected());
        if (start.completed() != null) {
            return start.completed();
        }
        try {
            return createNewOrder(command, start);
        } catch (RuntimeException e) {
            // 这次没下成，把认领还回去，让用户能用同一个 requestId 重试
            idempotencyGuard.release(start.token());
            throw e;
        }
    }

    /**
     * 购物车下单：一组同一商家的菜生成一张订单。
     * <p>
     * 流程与单菜品完全一致：Redis 幂等 → 用户锁 → 待支付上限 → 按 productId 升序逐件扣库存
     * （独立事务）→ 落单事务 → 失败回补 → 提交后确认/投递超时关单。
     * 区别只在库存从「一件」变成「多件」：任一件扣减失败，已扣的全部退回；
     * 订单事务失败或命中幂等原单时，同样退回本次多扣的全部库存。
     */
    public Order createCart(CartCreateCommand command) {
        OrderIdempotencyGuard.Start start = idempotencyGuard.begin(command.userId(),
                command.requestId(), command.expected());
        if (start.completed() != null) {
            return start.completed();
        }
        try {
            return createNewCartOrder(command, start);
        } catch (RuntimeException e) {
            idempotencyGuard.release(start.token());
            throw e;
        }
    }

    private Order createNewOrder(OrderCreateCommand command, OrderIdempotencyGuard.Start start) {
        int qty = orderPricingService.normalizeQuantity(command.quantity());
        String orderNo = creationGateway.nextOrderNo(command.userId());

        Order order = pendingGuard.withUserLock(command.userId(), () -> {
            // 先扣库存（独立事务，立即提交），再落单（另一个独立事务）。
            // 顺序不能反：先落单最坏是「钱收了没货」，先扣库存最坏是「少卖一份」，后者能对账修。
            pendingGuard.requirePendingOrdersBelow(command.userId());
            stockCoordinator.deduct(command.productId(), qty);
            OrderCreationGateway.Created created;
            try {
                created = creationGateway.create(new PlaceOrderCommand(command.userId(),
                        command.productId(), command.quantity(), command.userCouponId(),
                        start.token().requestId(), command.expected(), orderNo));
            } catch (RuntimeException e) {
                // 落单失败：把刚扣的库存退回去，再把原始异常抛出去
                stockCoordinator.releaseQuietly(orderNo, command.productId(), qty,
                        "ORDER_CREATE_FAILED");
                throw e;
            }
            if (!created.fresh()) {
                // 这单本该由更早的请求创建，本次扣的库存是多的，退回去
                stockCoordinator.releaseQuietly(orderNo, command.productId(), qty,
                        "DUPLICATE_REQUEST");
            }
            Order placed = created.order();
            fulfillment.afterLocked(placed, start);
            return placed;
        });

        // 提交事务并释放用户锁后确认库存、安排超时关单，到期时仍待支付才关单。
        // 发布器处理发送异常，漏发的订单由定时扫描兜底。
        fulfillment.afterUnlock(order);
        return fulfillment.withItems(order);
    }

    private Order createNewCartOrder(CartCreateCommand command, OrderIdempotencyGuard.Start start) {
        // 结构和数量先归一化；此时还没落库、没扣库存，参数错误直接失败即可
        List<OrderService.CartLine> lines = orderPricingService.normalizeCartItems(command.items());
        String orderNo = creationGateway.nextOrderNo(command.userId());

        Order order = pendingGuard.withUserLock(command.userId(), () -> {
            pendingGuard.requirePendingOrdersBelow(command.userId());
            // 扣库存前校验商品归属/上架与商家营业，避免扣到一半才发现不能结算
            CartOffer pricing = orderPricingService.priceCart(command.merchantId(), lines);
            // 明细保留用户选择顺序，扣库存按 productId 升序：两笔并发订单锁商品行的顺序一致，不会成环
            List<OrderItem> deducted = stockCoordinator.deductCart(orderNo, pricing.items());
            OrderCreationGateway.Created created;
            try {
                created = creationGateway.createCart(new PlaceCartOrderCommand(command.userId(),
                        command.merchantId(), lines, command.userCouponId(),
                        start.token().requestId(), command.expected(), orderNo));
            } catch (RuntimeException e) {
                stockCoordinator.releaseCart(orderNo, deducted, "ORDER_CREATE_FAILED");
                throw e;
            }
            if (!created.fresh()) {
                stockCoordinator.releaseCart(orderNo, deducted, "DUPLICATE_REQUEST");
            }
            Order placed = created.order();
            fulfillment.afterLocked(placed, start);
            return placed;
        });

        fulfillment.afterUnlock(order);
        return fulfillment.withItems(order);
    }
}
