package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.order.entity.OrderItem;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 下单与报价的商品/商家只读查询口。
 * <p>
 * {@code product} 与商家在默认库，订单在分片库；报价和落单都不该直接摸两张表的实体，
 * 所以「商品是否上架、属于哪个商家、商家是否营业、库存够不够」统一收在这里，
 * 对外只返回报价需要的快照 {@link ProductOffer} / {@link CartOffer}。
 * <p>
 * 本类不做任何写操作，也不开启事务；金额计算、券判定仍在 {@link OrderPricingService}。
 */
@Service
@RequiredArgsConstructor
public class OrderProductCatalog {

    private final ProductMapper productMapper;
    private final MerchantDirectory merchantDirectory;

    /** 单件商品的报价快照：商品与商家字段一次取齐，调用方不再直接依赖实体。 */
    public record ProductOffer(Long id, String title, Long merchantId, String merchantName,
                               BigDecimal salePrice, int stock, boolean merchantFound) {}

    /** 购物车整单快照：明细、原价与库存是否足够都在查询时算好。 */
    public record CartOffer(Long merchantId, String merchantName, List<OrderItem> items,
                            BigDecimal originalAmount, boolean inStock) {}

    /**
     * 商品必须存在且上架。商家只做附带读取并标记是否存在：报价要求商家存在，
     * 落单只用到商品上的 merchant_id，保持与改造前一致的校验范围。
     */
    public ProductOffer requireOnSale(Long productId) {
        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }
        MerchantDirectory.MerchantSnapshot merchant = merchantDirectory.find(product.getMerchantId());
        int stock = product.getStock() == null ? 0 : product.getStock();
        return new ProductOffer(product.getId(), product.getTitle(), product.getMerchantId(),
                merchant == null ? null : merchant.name(), product.getSalePrice(), stock,
                merchant != null);
    }

    /**
     * 读取商家和商品，校验营业/归属/上架，按当前售价生成明细与原价。
     * 下单和报价共用，保证两边对「能不能买」的判断一致。
     */
    public CartOffer priceCart(Long merchantId, List<OrderService.CartLine> lines) {
        MerchantDirectory.MerchantSnapshot merchant = requireOpenMerchant(merchantId);
        Map<Long, Product> products = loadProducts(lines);
        List<OrderItem> items = buildItems(merchantId, lines, products);
        BigDecimal originalAmount = items.stream()
                .map(OrderItem::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        boolean inStock = items.stream().allMatch(line -> {
            Product product = products.get(line.productId());
            int stock = product == null || product.getStock() == null ? 0 : product.getStock();
            return stock >= line.quantity();
        });
        return new CartOffer(merchant.id(), merchant.name(), List.copyOf(items), originalAmount, inStock);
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
        return productMapper.selectByIds(lines.stream().map(OrderService.CartLine::productId).toList())
                .stream()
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
        BigDecimal amount = product.getSalePrice()
                .multiply(BigDecimal.valueOf(line.quantity()))
                .setScale(2, RoundingMode.HALF_UP);
        return new OrderItem(product.getId(), product.getTitle(), product.getSalePrice(),
                line.quantity(), amount);
    }
}
