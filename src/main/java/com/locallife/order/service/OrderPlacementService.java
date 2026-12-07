package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.service.OrderAssembler.NewOrderSpec;
import com.locallife.order.service.OrderCouponService.CouponLock;
import com.locallife.order.service.OrderPricingService.SinglePricing;
import com.locallife.order.service.OrderProductCatalog.CartOffer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 落单事务：「锁券 + 金额校验 + 组装 + 插订单」在同一个分片库事务里完成。
 * <p>
 * 库存不在这里扣：{@code product} 在默认库、订单和券在分片库，两件事没法放进同一个事务。
 * 调用方 {@link OrderCreateService} 先扣库存（独立事务提交），再调这里落单；落单失败由调用方回补。
 * <p>
 * 锁顺序固定为「先商品行（在扣库存里）、后券行」：一笔订单只碰这两行，顺序一致就不可能成环。
 * 券的「能不能用」全部写在 UPDATE 的 WHERE 里，前面的 select 只负责给出可读的失败原因。
 * <p>
 * 事务边界在本类的方法上；跨类拆出来的都是无事务的查询/计算，不会把 {@code @Transactional}
 * 拆成自调用而失效。
 */
@Service
@RequiredArgsConstructor
public class OrderPlacementService {

    private final OrderPricingService orderPricingService;
    private final OrderCouponService orderCouponService;
    private final OrderAssembler orderAssembler;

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
            OrderService.AmountSnapshot expected) {}

    /**
     * 单菜品落单：锁券 + 插订单。**库存不在这里扣。**
     * <p>
     * 同一用户的同一个 requestId 由 orders.uk_user_request 限制只能落一单。
     */
    @Transactional
    public Order create(PlaceOrderCommand command) {
        SinglePricing pricing = orderPricingService.priceSingle(command.productId(),
                command.quantity());
        // 单菜品也写 items_json：库存回补/商家详情走同一套明细，旧单仍按摘要字段回退
        return place(new OrderPlacement(command.userId(), pricing.merchantId(),
                List.of(pricing.item()), pricing.originalAmount(), command.userCouponId(),
                command.requestId(), command.orderNo(), command.expected()));
    }

    /**
     * 购物车落单：一组同一商家的菜生成一张订单。
     * <p>
     * 与单菜品一样，库存不在这里扣；订单与券在同一个分片库里原子。
     * 金额在事务里按当前商品重新计算，并和用户确认的快照比对，防止报价后改价。
     */
    @Transactional
    public Order createCart(PlaceCartOrderCommand command) {
        CartOffer pricing = orderPricingService.priceCart(command.merchantId(), command.lines());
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
        CouponLock coupon = orderCouponService.lock(placement.userId(), placement.merchantId(),
                placement.userCouponId(), placement.originalAmount(), placement.orderNo());
        BigDecimal payAmount = orderPricingService.payAmount(placement.originalAmount(),
                coupon.discountAmount());
        // 在扣库存/锁券的同一事务里校验用户确认的金额；不一致时抛异常回滚库存和券
        OrderPricingService.requireExpectedAmounts(placement.expected(), placement.originalAmount(),
                coupon.discountAmount(), payAmount);
        // 购物车与单菜品走同一条事件：管理端索引按 order_no upsert，重复事件不会多行
        Order order = orderAssembler.assemble(new NewOrderSpec(placement.userId(),
                placement.merchantId(), placement.items(), placement.originalAmount(),
                coupon.discountAmount(), payAmount, coupon.couponId(), placement.requestId(),
                placement.orderNo()));
        return orderAssembler.insertAndPublish(order);
    }
}
