package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mq.OrderTimeoutPublisher;
import com.locallife.order.support.OrderNoGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 下单入口：Redis 查结果 → 请求认领 → 用户锁与待支付上限 → 事务下单，失败后查原单。
 * <p>
 * 为什么要单独一个 bean：如果在 {@code OrderService} 里自己调自己，
 * 事务代理不生效（自调用不走代理），{@code @Transactional} 会静默失效。
 * <p>
 * HTTP 请求频控在 AuthInterceptor 验签后、UserGuard 查库前执行，包含幂等重试。
 * Redis 读取、认领及用户锁获取失败时，暂时拒绝新下单。已提交订单的缓存回填失败仅记录日志，
 * 处理中短租期到期后可从数据库找回原单。数据库联合唯一键继续限制重复落单。
 * 用户锁覆盖待支付计数和事务提交，持锁时由 Redisson 看门狗续期，finally 释放。
 * <p>
 * 这里只编排「幂等 + 库存 + 落单」的顺序，Redis 幂等细节在 {@link OrderIdempotencyGuard}，
 * 参数校验与金额计算在 {@link OrderPricingService}，订单/券的原子写仍由 {@link OrderService} 完成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    private static final String PENDING_LOCK_PREFIX = "lock:order:pending:";

    private final OrderService orderService;
    private final OrderQueryService orderQueryService;
    private final OrderPricingService orderPricingService;
    private final OrderIdempotencyGuard idempotencyGuard;
    private final OrderMapper orderMapper;
    private final OrderTimeoutPublisher timeoutPublisher;
    private final RedissonClient redisson;
    private final InventoryService inventoryService;
    private final OrderNoGenerator orderNoGenerator;
    private final OrderUserIndex orderUserIndex;

    /** 落单结果：{@code fresh=false} 表示这单本来就存在，本次扣的库存要退回去。 */
    private record Created(Order order, boolean fresh) {}

    /** 一次请求的幂等上下文：命中原单时 completed 非空，否则继续走 claim + 下单。 */
    private record Started(OrderIdempotencyGuard.Token token, Order completed) {}

    @Value("${abuse.pending-orders.max:3}")
    private int maxPendingOrders;

    /**
     * @param expected 用户确认时看到的金额；非空时 Service 会在落库事务里校验，
     *                 防止报价与建单之间改价。
     */
    public Order create(OrderCreateCommand command) {
        Started started = start(command.userId(), command.requestId(), command.expected());
        if (started.completed() != null) {
            return started.completed();
        }
        try {
            return createNewOrder(command, started.token());
        } catch (RuntimeException e) {
            // 这次没下成，把认领还回去，让用户能用同一个 requestId 重试
            idempotencyGuard.release(started.token());
            throw e;
        }
    }

    /**
     * 购物车下单：一组同一商家的菜生成一张订单。
     * <p>
     * 流程与单菜品 {@link #create} 完全一致：Redis 幂等 → 用户锁 → 待支付上限 →
     * 按 productId 升序逐件扣库存（独立事务）→ 落单事务 → 失败回补 → 提交后确认/投递超时关单。
     * 区别只在库存从「一件」变成「多件」：任一件扣减失败，已扣的全部退回；
     * 订单事务失败或命中幂等原单时，同样退回本次多扣的全部库存。
     */
    public Order createCart(CartCreateCommand command) {
        Started started = start(command.userId(), command.requestId(), command.expected());
        if (started.completed() != null) {
            return started.completed();
        }
        try {
            return createNewCartOrder(command, started.token());
        } catch (RuntimeException e) {
            idempotencyGuard.release(started.token());
            throw e;
        }
    }

    /**
     * 幂等起手：先看 Redis 是否已有结果；没有则原子认领，认领失败说明另一个请求在跑，
     * 再读一次缓存，确实没有才按「处理中」拒绝。缓存未命中直接认领，正常新单不预查持久幂等键。
     */
    private Started start(Long userId, String requestId, OrderService.AmountSnapshot expected) {
        OrderIdempotencyGuard.Token token = idempotencyGuard.begin(userId, requestId);
        Order completed = completedOrder(userId, token, expected);
        if (completed != null) {
            return new Started(token, completed);
        }
        if (token.key() != null && !idempotencyGuard.claim(token)) {
            Order claimed = completedOrder(userId, token, expected);
            if (claimed == null) {
                throw OrderIdempotencyGuard.processing();
            }
            return new Started(token, claimed);
        }
        return new Started(token, null);
    }

    private Order completedOrder(Long userId, OrderIdempotencyGuard.Token token,
                                 OrderService.AmountSnapshot expected) {
        Order cached = idempotencyGuard.cachedOrder(userId, token.key());
        if (cached == null) {
            return null;
        }
        requireExpected(expected, cached);
        return orderQueryService.withItems(cached);
    }

    private Order createNewOrder(OrderCreateCommand command, OrderIdempotencyGuard.Token token) {
        int qty = orderPricingService.normalizeQuantity(command.quantity());
        String orderNo = orderNoGenerator.next(command.userId());

        RLock lock = redisson.getLock(PENDING_LOCK_PREFIX + command.userId());
        requirePendingOrderLock(lock);
        Order order;
        try {
            // 先扣库存（独立事务，立即提交），再落单（另一个独立事务）。
            // 顺序不能反：先落单最坏是「钱收了没货」，先扣库存最坏是「少卖一份」，后者能对账修。
            requirePendingOrdersBelow(command.userId());
            order = deductAndCreate(command, token, orderNo, qty);
            // 订单号 -> user_id 索引：支付回调、退款、关单只有单号，靠它找回分片键
            orderUserIndex.remember(order.getOrderNo(), order.getUserId());
            idempotencyGuard.complete(token, order);
        } finally {
            unlockPendingOrderLock(lock);
        }

        // 提交事务并释放用户锁后确认库存、安排超时关单，到期时仍待支付才关单。
        // 发布器处理发送异常，漏发的订单由定时扫描兜底。
        inventoryService.confirm(order.getOrderNo());
        timeoutPublisher.scheduleClose(order);
        return orderQueryService.withItems(order);
    }

    private Order deductAndCreate(OrderCreateCommand command, OrderIdempotencyGuard.Token token,
                                  String orderNo, int qty) {
        inventoryService.deduct(command.productId(), qty);
        Created created;
        try {
            created = createWithFailureFallback(new PlaceOrderCommand(command.userId(),
                    command.productId(), command.quantity(), command.userCouponId(),
                    token.requestId(), command.expected(), orderNo));
        } catch (RuntimeException e) {
            // 落单失败：把刚扣的库存退回去，再把原始异常抛出去
            releaseStockQuietly(orderNo, command.productId(), qty, "ORDER_CREATE_FAILED");
            throw e;
        }
        if (!created.fresh()) {
            // 这单本该由更早的请求创建，本次扣的库存是多的，退回去
            releaseStockQuietly(orderNo, command.productId(), qty, "DUPLICATE_REQUEST");
        }
        return created.order();
    }

    private Order createNewCartOrder(CartCreateCommand command, OrderIdempotencyGuard.Token token) {
        // 结构和数量先归一化；此时还没落库、没扣库存，参数错误直接失败即可
        List<OrderService.CartLine> lines = orderPricingService.normalizeCartItems(command.items());
        // 明细保留用户选择顺序，扣库存按 productId 升序：两笔并发订单锁商品行的顺序一致，不会成环
        List<OrderService.CartLine> deductOrder = new ArrayList<>(lines);
        deductOrder.sort(Comparator.comparing(OrderService.CartLine::productId));

        String orderNo = orderNoGenerator.next(command.userId());
        RLock lock = redisson.getLock(PENDING_LOCK_PREFIX + command.userId());
        requirePendingOrderLock(lock);
        Order order;
        try {
            requirePendingOrdersBelow(command.userId());
            // 扣库存前校验商品归属/上架与商家营业，避免扣到一半才发现不能结算
            orderPricingService.requireCartSellable(command.merchantId(), lines);

            List<OrderService.CartLine> deducted = deductCartStock(orderNo, deductOrder);
            Created created;
            try {
                created = createCartWithFailureFallback(new PlaceCartOrderCommand(command.userId(),
                        command.merchantId(), lines, command.userCouponId(), token.requestId(),
                        command.expected(), orderNo));
            } catch (RuntimeException e) {
                releaseCartStockQuietly(orderNo, deducted, "ORDER_CREATE_FAILED");
                throw e;
            }
            if (!created.fresh()) {
                releaseCartStockQuietly(orderNo, deducted, "DUPLICATE_REQUEST");
            }
            order = created.order();
            orderUserIndex.remember(order.getOrderNo(), order.getUserId());
            idempotencyGuard.complete(token, order);
        } finally {
            unlockPendingOrderLock(lock);
        }

        inventoryService.confirm(order.getOrderNo());
        timeoutPublisher.scheduleClose(order);
        return orderQueryService.withItems(order);
    }

    /**
     * 逐件扣库存，并记录「已经扣成功」的行。
     * 任一件失败时只回补已扣的部分，再抛原始异常；调用方拿到 deducted 后用于落单失败的回补。
     */
    private List<OrderService.CartLine> deductCartStock(String orderNo,
                                                        List<OrderService.CartLine> deductOrder) {
        List<OrderService.CartLine> deducted = new ArrayList<>(deductOrder.size());
        try {
            for (OrderService.CartLine line : deductOrder) {
                inventoryService.deduct(line.productId(), line.quantity());
                deducted.add(line);
            }
        } catch (RuntimeException e) {
            releaseCartStockQuietly(orderNo, deducted, "ORDER_CREATE_FAILED");
            throw e;
        }
        return deducted;
    }

    /**
     * 回补库存，但不让回补失败盖掉真正的业务异常。
     * 失败时只能靠日志和 V2 的预占表对账发现——这是 V1 明确接受的窗口。
     */
    private void releaseStockQuietly(String orderNo, Long productId, int qty, String reason) {
        try {
            inventoryService.release(orderNo, productId, qty, reason);
        } catch (RuntimeException e) {
            log.error("[下单] 库存回补失败，需人工核对 orderNo={} productId={} qty={} reason={}",
                    orderNo, productId, qty, reason, e);
        }
    }

    /** 多菜品回补：逆序退回已扣的每一件，单件失败只记日志，不影响其余菜品。 */
    private void releaseCartStockQuietly(String orderNo, List<OrderService.CartLine> deducted,
                                         String reason) {
        for (int i = deducted.size() - 1; i >= 0; i--) {
            OrderService.CartLine line = deducted.get(i);
            try {
                inventoryService.release(orderNo, line.productId(), line.quantity(), reason);
            } catch (RuntimeException e) {
                log.error("[下单] 库存回补失败，需人工核对 orderNo={} productId={} qty={} reason={}",
                        orderNo, line.productId(), line.quantity(), reason, e);
            }
        }
    }

    private void requireExpected(OrderService.AmountSnapshot expected, Order order) {
        OrderPricingService.requireExpectedAmounts(expected, order.getOriginalAmount(),
                order.getDiscountAmount(), order.getPayAmount());
    }

    /**
     * 正常新建订单；建单失败后再按 requestId 找回同一请求的原单。
     * <p>
     * 待支付检查和库存扣减都在调用方做完了，这里只负责把「订单 + 券」写进分片库。
     * {@link OrderService} 的事务代理完成回滚或提交异常处理后才抛到这里，补查在事务外进行。
     * 补查也失败时保留原始异常，不能将查不到结果误当作订单不存在。
     */
    private Created createWithFailureFallback(PlaceOrderCommand command) {
        try {
            return new Created(orderService.create(command), true);
        } catch (RuntimeException e) {
            if (!StringUtils.hasText(command.requestId())) {
                throw e;
            }
            Order existing;
            try {
                existing = findOrderByRequest(command.userId(), command.requestId());
            } catch (RuntimeException lookupFailure) {
                e.addSuppressed(lookupFailure);
                log.warn("[下单幂等] 失败后查单也失败，保留原始异常 userId={}",
                        command.userId(), lookupFailure);
                throw e;
            }
            if (existing != null) {
                requireExpected(command.expected(), existing);
                log.info("[下单幂等] 建单失败后找回原单 orderNo={}", existing.getOrderNo());
                return new Created(existing, false);
            }
            throw e;
        }
    }

    /**
     * 购物车版「建单失败后按 requestId 找回原单」。
     * 命中原单说明库存已经由更早的请求扣过，调用方要把本次多扣的退回（fresh=false）。
     */
    private Created createCartWithFailureFallback(PlaceCartOrderCommand command) {
        try {
            return new Created(orderService.createCart(command), true);
        } catch (RuntimeException e) {
            if (!StringUtils.hasText(command.requestId())) {
                throw e;
            }
            Order existing;
            try {
                existing = findOrderByRequest(command.userId(), command.requestId());
            } catch (RuntimeException lookupFailure) {
                e.addSuppressed(lookupFailure);
                log.warn("[下单幂等] 失败后查单也失败，保留原始异常 userId={}",
                        command.userId(), lookupFailure);
                throw e;
            }
            if (existing != null) {
                requireExpected(command.expected(), existing);
                log.info("[下单幂等] 购物车建单失败后找回原单 orderNo={}", existing.getOrderNo());
                return new Created(existing, false);
            }
            throw e;
        }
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

    /** 按 requestId 查单的返回体：只给找回订单所需字段。 */
    public record OrderRef(String orderNo, Integer status, Long productId, Integer quantity,
                           BigDecimal originalAmount, BigDecimal discountAmount,
                           BigDecimal payAmount) {}

    private void requirePendingOrderLock(RLock lock) {
        try {
            if (lock.tryLock()) {
                return;
            }
        } catch (RedisException e) {
            log.warn("[下单锁] Redis 不可用，暂时拒绝下单 key={}", lock.getName(), e);
            throw OrderIdempotencyGuard.unavailable();
        }
        throw new BizException(ResultCode.BIZ_ERROR, "下单处理中，请稍后重试");
    }

    private void unlockPendingOrderLock(RLock lock) {
        try {
            lock.unlock();
        } catch (RedisException | IllegalMonitorStateException e) {
            log.warn("[下单锁] 释放失败 key={}", lock.getName(), e);
        }
    }

    /**
     * 待支付上限：防「先把库存占住再说」。
     * <p>
     * 只数 {@code status = 10}，不排除已经过了 {@code pay_deadline} 的——那种单还占着库存，
     * 在关单事务跑完之前不该放行。代价是 MQ / 兜底扫描慢的几秒到几分钟里，本人会被一起挡住，
     * 这是刻意的取舍：宁可让本人多等一会儿，也不让「占库存」的成本变低。
     * <p>
     * <b>调用方必须已经持有 {@code lock:order:pending:{userId}}</b>。先查后插之间没有行锁：
     * 两个并发请求可以同时读到 2 笔、各自插入，最后挂 4 笔。串行化靠外面那把用户级锁，
     * 不能靠这里再查一次。用户锁获取发生 Redis 异常时，本次新下单会被拒绝。
     */
    private void requirePendingOrdersBelow(Long userId) {
        if (maxPendingOrders <= 0) {
            return;
        }
        Long pending = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getStatus, Order.WAIT_PAY));
        if (pending != null && pending >= maxPendingOrders) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "最多同时保留 " + maxPendingOrders + " 笔待支付订单，请先支付或取消");
        }
    }
}
