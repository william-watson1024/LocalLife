package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.AdminOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderItemJson;
import com.locallife.product.entity.Product;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单写路径：落单与关单。
 * <p>
 * 查询拆到 {@link OrderQueryService} / {@link OrderSearchService}，报价与金额计算拆到
 * {@link OrderPricingService}；这里只保留「订单 + 券在同一个分片库里的原子写」：
 * 下单时锁券插单，取消/超时时改状态、释放券、回补库存。
 * <p>
 * 事务边界仍在本类的方法上；跨类拆出来的都是无事务的查询/计算，不会把 {@code @Transactional}
 * 拆成自调用而失效。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    public static final String VOUCHER_USAGE_NOTE = "到店出示券码，由商户核销；每单限用一次，核销后不可退款。";
    /** 一次结算最多几行菜；和购物车行数上限对齐。 */
    public static final int MAX_CART_LINES = 20;

    private final OrderMapper orderMapper;
    private final UserCouponMapper userCouponMapper;
    private final InventoryService inventoryService;
    private final OrderItemJson orderItemJson;
    private final ApplicationEventPublisher events;
    private final OrderPricingService orderPricingService;
    private final OrderQueryService orderQueryService;
    private final OrderUserIndex orderUserIndex;

    @Value("${order.pay-timeout-seconds:900}")
    private long payTimeoutSeconds;

    public record OrderSearchItem(
            String orderNo, Integer status, String productTitle, String merchantName,
            Integer quantity, BigDecimal payAmount, LocalDateTime createdAt,
            LocalDateTime paidAt, LocalDateTime verifiedAt) {}

    public record Voucher(
            String orderNo,
            String voucherCode,
            Integer status,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            Long merchantId,
            String merchantName,
            String merchantAddress,
            String merchantPhone,
            String businessHours,
            String usageNote) {}

    /** 只读报价：不扣库存、不锁券、不走下单防刷。 */
    public record Quote(
            Long productId,
            String productTitle,
            Long merchantId,
            String merchantName,
            Integer quantity,
            BigDecimal originalAmount,
            BigDecimal discountAmount,
            BigDecimal payAmount,
            boolean inStock,
            int availableStock,
            Long userCouponId,
            boolean couponApplied,
            String couponReason,
            boolean estimated) {}

    /**
     * 购物车结算行。只保留商品与数量，金额/标题在服务端按当前商品重新计算。
     */
    public record CartLine(Long productId, Integer quantity) {}

    /**
     * 购物车报价：一组同一商家的菜。字段与单菜品 {@link Quote} 不同，
     * 因为购物车天然是一次多行、一个商家一张单。
     */
    public record CartQuote(
            Long merchantId,
            String merchantName,
            List<OrderItem> items,
            BigDecimal originalAmount,
            BigDecimal discountAmount,
            BigDecimal payAmount,
            boolean inStock,
            boolean couponApplied,
            String couponReason,
            Long userCouponId) {}

    /**
     * 用户确认时看到的金额快照。create 传入后，Java 在扣库存/锁券的同一事务里
     * 校验重新计算出的金额，避免报价与落库之间商品改价。
     */
    public record AmountSnapshot(BigDecimal originalAmount, BigDecimal discountAmount,
                                 BigDecimal payAmount) {}

    /** 锁券结果：券 id 与本次可抵扣金额；没用券时 couponId 为 null、抵扣为 0。 */
    private record CouponLock(Long couponId, BigDecimal discountAmount) {}

    /** 组装订单行所需字段；参数多且都是订单自身的属性，收成一个私有规格对象。 */
    private record NewOrderSpec(
            Long userId,
            Long merchantId,
            List<OrderItem> items,
            BigDecimal originalAmount,
            BigDecimal discountAmount,
            BigDecimal payAmount,
            Long userCouponId,
            String requestId,
            String orderNo) {}

    /**
     * 落单要素：明细与金额的来源因入口而异（单菜品/购物车），锁券之后的步骤统一走
     * {@link #place}，避免两条下单路径的金额校验和事件语义漂移。
     */
    private record OrderPlacement(
            Long userId,
            Long merchantId,
            List<OrderItem> items,
            BigDecimal originalAmount,
            Long userCouponId,
            String requestId,
            String orderNo,
            AmountSnapshot expected) {}

    /**
     * 估算报价。字段语义见 {@link Quote}，具体规则在 {@link OrderPricingService#quote}：
     * 数量范围、单价 × 数量、券的适用条件，与下单路径共用同一套判定。
     */
    public Quote quote(Long userId, Long productId, Integer quantity, Long userCouponId) {
        return orderPricingService.quote(userId, productId, quantity, userCouponId);
    }

    /**
     * 落单：锁券 + 插订单。**库存不在这里扣。**
     * <p>
     * 分库后 {@code product} 在默认库、订单和券在分片库，两件事没法放进同一个事务。
     * 所以顺序被拆到 {@code OrderCreateService}：先 {@link InventoryService#deduct}（独立事务提交），
     * 再调这里落单；落单失败由调用方回补。本方法只保证订单和券在**同一个分片库**里原子。
     * <p>
     * 同一用户的同一个 requestId 由 orders.uk_user_request 限制只能落一单。
     * <p>
     * 锁顺序固定为「先商品行（在 deduct 里）、后券行」：一笔订单只碰这两行，顺序一致就不可能成环。
     * 券的「能不能用」全部写在 UPDATE 的 WHERE 里，前面的 select 只负责给出可读的失败原因。
     */
    @Transactional
    public Order create(PlaceOrderCommand command) {
        int qty = orderPricingService.normalizeQuantity(command.quantity());
        Product product = orderPricingService.requireOnSaleProduct(command.productId());
        OrderItem item = orderPricingService.item(product, qty);
        // 单菜品也写 items_json：库存回补/商家详情走同一套明细，旧单仍按摘要字段回退
        return place(new OrderPlacement(command.userId(), product.getMerchantId(), List.of(item),
                item.amount(), command.userCouponId(), command.requestId(), command.orderNo(),
                command.expected()));
    }

    /**
     * 购物车落单：一组同一商家的菜生成一张订单。
     * <p>
     * 与单菜品 {@link #create} 相同，库存不在这里扣；订单与券在同一个分片库里原子。
     * 金额在事务里按当前商品重新计算，并和用户确认的快照比对，防止报价后改价。
     */
    @Transactional
    public Order createCart(PlaceCartOrderCommand command) {
        List<CartLine> lines = orderPricingService.normalizeCartItems(command.lines());
        OrderPricingService.CartPricing pricing =
                orderPricingService.priceCart(command.merchantId(), lines);
        return place(new OrderPlacement(command.userId(), command.merchantId(), pricing.items(),
                pricing.originalAmount(), command.userCouponId(), command.requestId(),
                command.orderNo(), command.expected()));
    }

    /**
     * 落单唯一入口：锁券、算实付、校验用户确认的金额，插单并发布管理端索引事件。
     * <p>
     * 单菜品和购物车只在明细/金额来源上不同，锁券之后的步骤必须完全一致：
     * 金额校验、订单行组装和管理端索引事件都只有这一份。
     */
    private Order place(OrderPlacement placement) {
        CouponLock coupon = lockCoupon(placement.userId(), placement.merchantId(),
                placement.userCouponId(), placement.originalAmount(), placement.orderNo());
        BigDecimal payAmount = orderPricingService.payAmount(placement.originalAmount(),
                coupon.discountAmount());
        // 在扣库存/锁券的同一事务里校验用户确认的金额；不一致时抛异常回滚库存和券
        OrderPricingService.requireExpectedAmounts(placement.expected(), placement.originalAmount(),
                coupon.discountAmount(), payAmount);
        // 购物车与单菜品走同一条事件：管理端索引按 order_no upsert，重复事件不会多行
        Order order = newOrder(new NewOrderSpec(placement.userId(), placement.merchantId(),
                placement.items(), placement.originalAmount(), coupon.discountAmount(), payAmount,
                coupon.couponId(), placement.requestId(), placement.orderNo()));
        return insertAndPublish(order);
    }

    /**
     * 锁券并把「能不能用」的判定落到订单上。
     * <p>
     * 券的可用性由 {@link OrderPricingService#checkCoupon} 先给出可读原因，真正的互斥仍靠
     * UPDATE 里的条件：并发订单同时读到可用，只有一个能把状态从 0 改成 1。
     */
    private CouponLock lockCoupon(Long userId, Long merchantId, Long userCouponId,
                                  BigDecimal originalAmount, String orderNo) {
        if (userCouponId == null) {
            return new CouponLock(null, BigDecimal.ZERO);
        }
        UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
        OrderPricingService.CouponIssue issue =
                orderPricingService.checkCoupon(coupon, userId, merchantId, originalAmount);
        if (issue != null) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    orderPricingService.couponMessage(issue, coupon));
        }
        if (userCouponMapper.lock(coupon.getId(), userId, orderNo) == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "优惠券刚被别的订单占用，请重新选择");
        }
        // 券不能把订单减成负数
        return new CouponLock(coupon.getId(), coupon.getDiscountAmount().min(originalAmount));
    }

    /** 插单并发布管理端索引事件；事件在事务提交后由监听器消费，写失败只记日志。 */
    private Order insertAndPublish(Order order) {
        orderMapper.insert(order);
        // 事务提交后由 AdminOrderListener 写管理端全状态索引；写失败只记日志，不影响下单
        events.publishEvent(AdminOrderEvent.created(order));
        return order;
    }

    /** 组装订单行：汇总字段取第一件/总数量，明细写 items_json。 */
    private Order newOrder(NewOrderSpec spec) {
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

    /** 取消：条件更新做守卫，影响行数为 0 就是状态不允许 */
    @Transactional
    public void cancel(Long userId, String orderNo) {
        Order order = orderQueryService.detail(userId, orderNo);
        if (!close(order, Order.CANCELLED, false)) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单当前状态不允许取消");
        }
    }

    /**
     * 超时关单。返回 false 表示这条已经被别人处理了（用户取消、支付成功、或另一个消费者先到），
     * 调用方当成正常结果跳过即可，不要重试。
     */
    @Transactional
    public boolean closeExpired(Order order) {
        return close(order, Order.TIMEOUT_CLOSED, true);
    }

    /** 只有单号的入口（超时关单消息）：先经索引拿到 user_id，再按分片键路由。 */
    public Order findByOrderNo(String orderNo) {
        Long userId = orderUserIndex.userIdOf(orderNo);
        return userId == null ? null : orderMapper.selectByOrderNo(userId, orderNo);
    }

    /** 兜底扫描用：截止时间早于 before 的待支付订单。 */
    public List<Order> findExpiredBefore(LocalDateTime before, int limit) {
        return orderMapper.findExpired(before, limit);
    }

    /**
     * 关单的唯一入口：改状态、释放券、回补库存。
     * <p>
     * 前三件事写在订单分片库的同一个事务里；库存回补在默认库，只能等提交后再做
     * （{@link InventoryService#releaseAfterCommit}）。所以最坏情况是「单关了、库存晚几毫秒退回」，
     * 而不是「单没关、库存先退了」。
     * <p>
     * {@code requireDeadlinePassed} 是关单任务专用的保险：即使消息被提前投递
     * （时钟偏差、或者上游把 deadline 往后调了），也不会把还没到点的订单关掉。
     *
     * @return true 本次真正关掉了；false 说明状态已经不是待支付，什么都没改
     */
    private boolean close(Order o, int targetStatus, boolean requireDeadlinePassed) {
        LocalDateTime closedAt = LocalDateTime.now();
        LambdaUpdateWrapper<Order> guard = new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, o.getUserId())
                .eq(Order::getOrderNo, o.getOrderNo())
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, targetStatus)
                .set(Order::getClosedAt, closedAt);
        if (requireDeadlinePassed) {
            guard.lt(Order::getPayDeadline, LocalDateTime.now());
        }
        if (orderMapper.update(null, guard) == 0) {
            return false;
        }

        // 条件更新不回填实体，给管理端索引事件补上关单后的状态与时间；
        // AFTER_COMMIT 监听器按 order_no upsert，写失败只记日志，不影响关单。
        o.setStatus(targetStatus);
        o.setClosedAt(closedAt);
        events.publishEvent(AdminOrderEvent.closed(o));

        releaseCoupon(o.getOrderNo(), o.getUserId());
        // 多菜品：按明细逐件回补；旧单 items_json 为空时 resolve 会回退到 product_id/quantity
        List<OrderItem> items = orderItemJson.resolve(o);
        if (items.isEmpty()) {
            log.warn("[关单] 订单没有可回补的明细 orderNo={}", o.getOrderNo());
            return true;
        }
        inventoryService.releaseAfterCommit(o.getOrderNo(), items,
                targetStatus == Order.CANCELLED ? "USER_CANCEL" : "TIMEOUT_CLOSE");
        return true;
    }

    /**
     * 释放券，顺手判过期。
     * <p>
     * 券在下单时是「没过期」才锁得上的，但订单可能挂着好几分钟，这期间它可能到期。
     * 直接置回 0 会让「我的券」里出现一张「未使用但已过期」的券，要等过期任务下一轮才修；
     * 放进同一条 UPDATE 里用 CASE 分流，关单这一刻状态就是对的。
     */
    private void releaseCoupon(String orderNo, Long userId) {
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getOrderNo, orderNo)
                .eq(UserCoupon::getStatus, UserCoupon.LOCKED)
                .set(UserCoupon::getOrderNo, null)
                .setSql("status = CASE WHEN expire_at <= NOW() THEN 3 ELSE 0 END"));
    }
}
