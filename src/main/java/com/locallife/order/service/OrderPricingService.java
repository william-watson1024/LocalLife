package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.service.OrderCouponService.CouponSelection;
import com.locallife.order.service.OrderProductCatalog.CartOffer;
import com.locallife.order.service.OrderProductCatalog.ProductOffer;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 订单报价与金额计算。
 * <p>
 * 把「能不能买、买多少钱」从下单/关单流程里拆出来：
 * 数量与购物车行归一化、券可用性判定、金额计算都在这里，报价（只读）和下单（写）共用同一套规则。
 * 商品与商家的读取在 {@link OrderProductCatalog}，券的判定在 {@link OrderCouponService}。
 * <p>
 * 本类不做任何写操作，也不开启事务；券的锁定、库存扣减仍由 {@link OrderPlacementService}
 * 和 {@link OrderCreateService} 在各自的事务边界里完成。
 */
@Service
@RequiredArgsConstructor
public class OrderPricingService {

    private final OrderProductCatalog productCatalog;
    private final OrderCouponService couponService;

    @Value("${order.max-quantity:9}")
    private int maxQuantity;

    /** 单菜品落单用的价格快照：商家、明细行与原价，锁券和组装订单都够用。 */
    public record SinglePricing(Long merchantId, OrderItem item, BigDecimal originalAmount) {}

    /**
     * 估算报价。规则与落单共用：数量范围、单价 × 数量、券的适用条件；
     * 区别只在于这里全是读操作，库存和券状态都不会被改写。
     * <p>
     * 券不可用时对外只说「优惠券不可用」，不区分不存在与非本人，避免拿券 id 试探归属；
     * 同时仍返回未用券的价格，让 Agent 能明确告诉用户这张券没抵扣。
     */
    public OrderService.Quote quote(Long userId, Long productId, Integer quantity, Long userCouponId) {
        int qty = normalizeQuantity(quantity);
        ProductOffer offer = productCatalog.requireOnSale(productId);
        if (!offer.merchantFound()) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        BigDecimal originalAmount = amount(offer.salePrice(), qty);
        CouponSelection coupon = couponService.evaluate(userId, userCouponId, offer.merchantId(),
                originalAmount);
        return new OrderService.Quote(
                offer.id(),
                offer.title(),
                offer.merchantId(),
                offer.merchantName(),
                qty,
                originalAmount,
                coupon.discountAmount(),
                payAmount(originalAmount, coupon.discountAmount()),
                offer.stock() >= qty,
                offer.stock(),
                coupon.couponId(),
                coupon.applied(),
                coupon.reason(),
                true);
    }

    /**
     * 购物车报价。校验规则与购物车落单共用：行数、数量、商品归属/上架、商家营业。
     * 只读，不扣库存、不锁券。券不可用时返回 couponApplied=false 和原价，不抛错。
     */
    public OrderService.CartQuote quoteCart(Long userId, Long merchantId,
                                            List<OrderService.CartLine> lines, Long userCouponId) {
        CartOffer offer = priceCart(merchantId, lines);
        CouponSelection coupon = couponService.evaluate(userId, userCouponId, merchantId,
                offer.originalAmount());
        return new OrderService.CartQuote(
                offer.merchantId(),
                offer.merchantName(),
                offer.items(),
                offer.originalAmount(),
                coupon.discountAmount(),
                payAmount(offer.originalAmount(), coupon.discountAmount()),
                offer.inStock(),
                coupon.applied(),
                coupon.reason(),
                coupon.couponId());
    }

    /** 单菜品落单：数量校验 + 商品/商家校验 + 明细与原价。 */
    public SinglePricing priceSingle(Long productId, Integer quantity) {
        int qty = normalizeQuantity(quantity);
        ProductOffer offer = productCatalog.requireOnSale(productId);
        OrderItem item = item(offer, qty);
        return new SinglePricing(offer.merchantId(), item, item.amount());
    }

    /**
     * 购物车落单/报价的共用入口：先归一化行，再按当前商品重新定价。
     * 调用方拿到的是同一份明细，避免校验用一套数据、落库用另一套。
     */
    public CartOffer priceCart(Long merchantId, List<OrderService.CartLine> lines) {
        return productCatalog.priceCart(merchantId, normalizeCartItems(lines));
    }

    /**
     * 归一化购物车结算行：非空、最多 {@value OrderService#MAX_CART_LINES} 行、商品不重复、
     * 数量在 1–{@code order.max-quantity} 之间。保持请求里的顺序（明细和摘要按用户选择展示），
     * 扣库存时由调用方另排成 productId 升序，避免并发订单以相反顺序锁商品行。
     */
    public List<OrderService.CartLine> normalizeCartItems(List<OrderService.CartLine> lines) {
        requireCartSize(lines);
        Set<Long> seen = new HashSet<>();
        List<OrderService.CartLine> normalized = new ArrayList<>(lines.size());
        for (OrderService.CartLine line : lines) {
            requireUniqueCartLine(line, seen);
            normalized.add(new OrderService.CartLine(line.productId(),
                    normalizeQuantity(line.quantity())));
        }
        return normalized;
    }

    public int normalizeQuantity(Integer quantity) {
        int qty = quantity == null ? 1 : quantity;
        if (qty < 1 || qty > maxQuantity) {
            throw new BizException(ResultCode.PARAM_ERROR, "购买数量需在 1–" + maxQuantity + " 之间");
        }
        return qty;
    }

    /** 实付金额：原价减优惠，四舍五入到分；报价和落单共用，避免两处算法漂移。 */
    public BigDecimal payAmount(BigDecimal originalAmount, BigDecimal discountAmount) {
        return originalAmount.subtract(discountAmount).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 校验用户确认的金额与当前计算金额一致。expected 为空时跳过校验；只校验非空字段。
     */
    public static void requireExpectedAmounts(OrderService.AmountSnapshot expected,
                                              BigDecimal originalAmount, BigDecimal discountAmount,
                                              BigDecimal payAmount) {
        if (expected == null) {
            return;
        }
        requireSameAmount(expected.originalAmount(), originalAmount, "价格已变化，请重新确认");
        requireSameAmount(expected.discountAmount(), discountAmount, "优惠已变化，请重新确认");
        requireSameAmount(expected.payAmount(), payAmount, "价格已变化，请重新确认");
    }

    /** 单件明细：价格与金额都按下单时的商品售价计算。 */
    private OrderItem item(ProductOffer offer, int quantity) {
        return new OrderItem(offer.id(), offer.title(), offer.salePrice(), quantity,
                amount(offer.salePrice(), quantity));
    }

    private BigDecimal amount(BigDecimal salePrice, int quantity) {
        return salePrice.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
    }

    private void requireCartSize(List<OrderService.CartLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择商品");
        }
        if (lines.size() > OrderService.MAX_CART_LINES) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "一次最多结算 " + OrderService.MAX_CART_LINES + " 件商品");
        }
    }

    private void requireUniqueCartLine(OrderService.CartLine line, Set<Long> seen) {
        if (line == null || line.productId() == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少商品");
        }
        if (!seen.add(line.productId())) {
            throw new BizException(ResultCode.PARAM_ERROR, "商品重复，请合并数量");
        }
    }

    private static void requireSameAmount(BigDecimal expected, BigDecimal actual, String message) {
        if (expected != null && (actual == null || expected.compareTo(actual) != 0)) {
            throw new BizException(ResultCode.BIZ_ERROR, message);
        }
    }
}
