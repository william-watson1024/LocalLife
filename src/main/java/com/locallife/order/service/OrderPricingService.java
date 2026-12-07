package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.OrderItem;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 订单报价与金额计算。
 * <p>
 * 把「能不能买、买多少钱」从 {@link OrderService} 的下单/关单流程里拆出来：
 * 数量与购物车行归一化、商品与商家校验、券可用性判定、金额计算都在这里，
 * 报价（只读）和下单（写）共用同一套规则，避免两条路径对同一张单给出不同结论。
 * <p>
 * 本类不做任何写操作，也不开启事务；券的锁定、库存扣减仍由 {@link OrderService}
 * 和 {@code OrderCreateService} 在各自的事务边界里完成。
 */
@Service
@RequiredArgsConstructor
public class OrderPricingService {

    private final ProductMapper productMapper;
    private final MerchantDirectory merchantDirectory;
    private final UserCouponMapper userCouponMapper;

    @Value("${order.max-quantity:9}")
    private int maxQuantity;

    /** 购物车价格计算结果的内部快照：商家、明细、总额和商品行（算库存用）。 */
    public record CartPricing(MerchantDirectory.MerchantSnapshot merchant, List<OrderItem> items,
                              BigDecimal originalAmount, Map<Long, Product> products) {}

    /** 券不可用的原因；null 表示可用。下单和报价共用同一套判定顺序。 */
    public enum CouponIssue {
        MISSING,
        NOT_OWNER,
        NOT_UNUSED,
        EXPIRED,
        MERCHANT_MISMATCH,
        BELOW_THRESHOLD
    }

    /**
     * 估算报价。规则与 {@code OrderService#create} 共用：数量范围、单价 × 数量、券的适用条件；
     * 区别只在于这里全是读操作，库存和券状态都不会被改写。
     * <p>
     * 券不可用时对外只说「优惠券不可用」，不区分不存在与非本人，避免拿券 id 试探归属；
     * 同时仍返回未用券的价格，让 Agent 能明确告诉用户这张券没抵扣。
     */
    public OrderService.Quote quote(Long userId, Long productId, Integer quantity, Long userCouponId) {
        int qty = normalizeQuantity(quantity);

        Product product = requireOnSaleProduct(productId);
        MerchantDirectory.MerchantSnapshot merchant = merchantDirectory.find(product.getMerchantId());
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        BigDecimal originalAmount = item(product, qty).amount();

        BigDecimal discountAmount = BigDecimal.ZERO;
        boolean couponApplied = false;
        String couponReason = null;
        Long appliedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
            if (checkCoupon(coupon, userId, merchant.id(), originalAmount) == null) {
                couponApplied = true;
                discountAmount = coupon.getDiscountAmount().min(originalAmount);
                appliedCouponId = coupon.getId();
            } else {
                couponReason = "优惠券不可用";
            }
        }

        int availableStock = product.getStock() == null ? 0 : product.getStock();
        return new OrderService.Quote(
                product.getId(),
                product.getTitle(),
                merchant.id(),
                merchant.name(),
                qty,
                originalAmount,
                discountAmount,
                payAmount(originalAmount, discountAmount),
                availableStock >= qty,
                availableStock,
                appliedCouponId,
                couponApplied,
                couponReason,
                true);
    }

    /**
     * 购物车报价。校验规则与 {@code OrderService#createCart} 共用：行数、数量、商品归属/上架、商家营业。
     * 只读，不扣库存、不锁券。券不可用时返回 couponApplied=false 和原价，不抛错。
     */
    public OrderService.CartQuote quoteCart(Long userId, Long merchantId, List<OrderService.CartLine> lines,
                                            Long userCouponId) {
        CartPricing pricing = priceCart(merchantId, normalizeCartItems(lines));

        BigDecimal originalAmount = pricing.originalAmount();
        BigDecimal discountAmount = BigDecimal.ZERO;
        boolean couponApplied = false;
        String couponReason = null;
        Long appliedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
            if (checkCoupon(coupon, userId, merchantId, originalAmount) == null) {
                couponApplied = true;
                discountAmount = coupon.getDiscountAmount().min(originalAmount);
                appliedCouponId = coupon.getId();
            } else {
                couponReason = "优惠券不可用";
            }
        }

        boolean inStock = pricing.items().stream().allMatch(line -> {
            Product product = pricing.products().get(line.productId());
            int stock = product == null || product.getStock() == null ? 0 : product.getStock();
            return stock >= line.quantity();
        });
        return new OrderService.CartQuote(
                pricing.merchant().id(),
                pricing.merchant().name(),
                pricing.items(),
                originalAmount,
                discountAmount,
                payAmount(originalAmount, discountAmount),
                inStock,
                couponApplied,
                couponReason,
                appliedCouponId);
    }

    /**
     * 校验并在下单前确认这组菜可以结算（商品存在/上架、属于该商家、商家营业）。
     * {@code OrderCreateService} 在扣库存前先调一次，避免扣到一半才发现跨商家或店铺停业。
     */
    public void requireCartSellable(Long merchantId, List<OrderService.CartLine> normalizedLines) {
        priceCart(merchantId, normalizedLines);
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

    /** 单件明细：价格与金额都按下单时的商品售价计算。 */
    public OrderItem item(Product product, int quantity) {
        BigDecimal amount = product.getSalePrice()
                .multiply(BigDecimal.valueOf(quantity))
                .setScale(2, RoundingMode.HALF_UP);
        return new OrderItem(product.getId(), product.getTitle(),
                product.getSalePrice(), quantity, amount);
    }

    /** 实付金额：原价减优惠，四舍五入到分；报价和落单共用，避免两处算法漂移。 */
    public BigDecimal payAmount(BigDecimal originalAmount, BigDecimal discountAmount) {
        return originalAmount.subtract(discountAmount).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 读取商家和商品，校验归属/上架/营业，按当前售价生成明细。
     * 下单和报价共用，保证两边对「能不能买」的判断一致。
     */
    public CartPricing priceCart(Long merchantId, List<OrderService.CartLine> lines) {
        MerchantDirectory.MerchantSnapshot merchant = requireOpenMerchant(merchantId);
        Map<Long, Product> products = loadProducts(lines);
        List<OrderItem> items = buildItems(merchantId, lines, products);
        BigDecimal originalAmount = items.stream()
                .map(OrderItem::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        return new CartPricing(merchant, List.copyOf(items), originalAmount, products);
    }

    /**
     * 校验用户确认的金额与当前计算金额一致。expected 为空时跳过校验；只校验非空字段。
     */
    public static void requireExpectedAmounts(OrderService.AmountSnapshot expected, BigDecimal originalAmount,
                                              BigDecimal discountAmount, BigDecimal payAmount) {
        if (expected == null) {
            return;
        }
        requireSameAmount(expected.originalAmount(), originalAmount, "价格已变化，请重新确认");
        requireSameAmount(expected.discountAmount(), discountAmount, "优惠已变化，请重新确认");
        requireSameAmount(expected.payAmount(), payAmount, "价格已变化，请重新确认");
    }

    /**
     * 校验券能否用于这笔订单。单菜品路径的商家取自商品，购物车路径直接传结算商家，
     * 两条路径共用同一套规则，避免平台券只通了一条路。
     */
    public CouponIssue checkCoupon(UserCoupon coupon, Long userId, Long merchantId,
                                   BigDecimal originalAmount) {
        if (coupon == null) {
            return CouponIssue.MISSING;
        }
        if (!coupon.getUserId().equals(userId)) {
            return CouponIssue.NOT_OWNER;
        }
        if (!Objects.equals(coupon.getStatus(), 0)) {
            return CouponIssue.NOT_UNUSED;
        }
        if (coupon.getExpireAt() == null || coupon.getExpireAt().isBefore(LocalDateTime.now())) {
            return CouponIssue.EXPIRED;
        }
        if (coupon.getMerchantId() != null && !coupon.getMerchantId().equals(merchantId)) {
            return CouponIssue.MERCHANT_MISMATCH;
        }
        if (coupon.getThresholdAmount() != null
                && coupon.getThresholdAmount().compareTo(originalAmount) > 0) {
            return CouponIssue.BELOW_THRESHOLD;
        }
        return null;
    }

    /**
     * 下单侧的券错误文案。不存在与不是本人统一成「优惠券不可用」，
     * 不让调用方靠错误信息区分「这张券不存在」和「这张券是别人的」。
     */
    public String couponMessage(CouponIssue issue, UserCoupon coupon) {
        return switch (issue) {
            case MISSING, NOT_OWNER -> "优惠券不可用";
            case NOT_UNUSED -> "优惠券已被使用或已锁定";
            case EXPIRED -> "优惠券已过期";
            case MERCHANT_MISMATCH -> "该券不适用于此商家";
            case BELOW_THRESHOLD -> "未满 " + coupon.getThresholdAmount() + " 元，无法使用该券";
        };
    }

    /** 商品必须存在且上架；单菜品报价和下单共用同一句错误文案。 */
    public Product requireOnSaleProduct(Long productId) {
        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }
        return product;
    }

    private MerchantDirectory.MerchantSnapshot requireOpenMerchant(Long merchantId) {
        if (merchantId == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少商家");
        }
        MerchantDirectory.MerchantSnapshot merchant = merchantDirectory.find(merchantId);
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        if (merchant.status() == null || merchant.status() != 1
                || merchant.openStatus() == null || merchant.openStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "商家暂停营业");
        }
        return merchant;
    }

    private Map<Long, Product> loadProducts(List<OrderService.CartLine> lines) {
        List<Long> productIds = lines.stream().map(OrderService.CartLine::productId).toList();
        return productMapper.selectByIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, product -> product));
    }

    private List<OrderItem> buildItems(Long merchantId, List<OrderService.CartLine> lines,
                                       Map<Long, Product> products) {
        List<OrderItem> items = new ArrayList<>(lines.size());
        for (OrderService.CartLine line : lines) {
            items.add(buildCartItem(merchantId, line, products));
        }
        return items;
    }

    private OrderItem buildCartItem(Long merchantId, OrderService.CartLine line,
                                    Map<Long, Product> products) {
        Product product = products.get(line.productId());
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }
        if (!merchantId.equals(product.getMerchantId())) {
            throw new BizException(ResultCode.PARAM_ERROR, "商品不属于该商家，请按商家分别结算");
        }
        return item(product, line.quantity());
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
