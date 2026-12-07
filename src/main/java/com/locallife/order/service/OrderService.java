package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单模块的写路径门面：对外保留落单、取消/超时关单与按单号/截止时间找单的入口。
 * <p>
 * 具体职责已经拆开：落单事务在 {@link OrderPlacementService}，关单与关单前找单在
 * {@link OrderCloseService}，报价与金额计算在 {@link OrderPricingService}，查询在
 * {@link OrderQueryService} / {@link OrderSearchService}。本类只做参数转交，
 * 让已有调用方与测试的签名保持不变。
 * <p>
 * 事务边界在具体协作者的方法上；这里不做任何自调用，不会把 {@code @Transactional} 拆到失效。
 */
@Service
@RequiredArgsConstructor
public class OrderService {

    public static final String VOUCHER_USAGE_NOTE = "到店出示券码，由商户核销；每单限用一次，核销后不可退款。";
    /** 一次结算最多几行菜；和购物车行数上限对齐。 */
    public static final int MAX_CART_LINES = 20;

    private final OrderPlacementService orderPlacementService;
    private final OrderCloseService orderCloseService;
    private final OrderPricingService orderPricingService;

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

    /**
     * 估算报价。字段语义见 {@link Quote}，具体规则在 {@link OrderPricingService#quote}：
     * 数量范围、单价 × 数量、券的适用条件，与下单路径共用同一套判定。
     */
    public Quote quote(Long userId, Long productId, Integer quantity, Long userCouponId) {
        return orderPricingService.quote(userId, productId, quantity, userCouponId);
    }

    /** 单菜品落单：锁券 + 插订单；库存由 {@link OrderCreateService} 在调用前扣减。 */
    public Order create(PlaceOrderCommand command) {
        return orderPlacementService.create(command);
    }

    /** 购物车落单：一组同一商家的菜生成一张订单；订单与券在同一个分片库里原子。 */
    public Order createCart(PlaceCartOrderCommand command) {
        return orderPlacementService.createCart(command);
    }

    /** 取消：条件更新做守卫，影响行数为 0 就是状态不允许 */
    public void cancel(Long userId, String orderNo) {
        orderCloseService.cancel(userId, orderNo);
    }

    /**
     * 超时关单。返回 false 表示这条已经被别人处理了（用户取消、支付成功、或另一个消费者先到），
     * 调用方当成正常结果跳过即可，不要重试。
     */
    public boolean closeExpired(Order order) {
        return orderCloseService.closeExpired(order);
    }

    /** 只有单号的入口（超时关单消息）：先经索引拿到 user_id，再按分片键路由。 */
    public Order findByOrderNo(String orderNo) {
        return orderCloseService.findByOrderNo(orderNo);
    }

    /** 兜底扫描用：截止时间早于 before 的待支付订单。 */
    public List<Order> findExpiredBefore(LocalDateTime before, int limit) {
        return orderCloseService.findExpiredBefore(before, limit);
    }
}
