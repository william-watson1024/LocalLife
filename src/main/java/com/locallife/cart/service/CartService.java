package com.locallife.cart.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.cart.entity.CartItem;
import com.locallife.cart.mapper.CartItemMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.service.OrderService;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 购物车：加购、改数量、删除、按商家分组展示。
 * <p>
 * 所有方法第一参数都是 {@code userId}，只允许 Controller 从 {@code UserContext.userId()} 取，
 * 不接受前端传 user_id。购物车只存 product_id + quantity，价格/标题/库存读时回查商品，
 * 商品被删除或下架时行仍返回并标记 status，用户才有机会删掉它。
 * <p>
 * 结算（报价/下单）不在这里：跨商家要按商家分组，每组一张单，见
 * {@link OrderService#quoteCart} 和 {@code OrderCreateService#createCart}。
 */
@Service
@RequiredArgsConstructor
public class CartService {

    private final CartItemMapper cartItemMapper;
    private final ProductMapper productMapper;
    private final MerchantMapper merchantMapper;

    /** 单行数量上限与下单校验共用同一配置，避免购物车能加到 9、下单却按 5 校验。 */
    @Value("${order.max-quantity:9}")
    private int maxQuantity;

    /** 购物车展示行。商品不存在时 productTitle/price/stock 为 null，status=0。 */
    public record CartRow(
            Long cartItemId,
            Long productId,
            String productTitle,
            BigDecimal price,
            Integer quantity,
            BigDecimal amount,
            Integer stock,
            Integer status) {}

    /** 一个商家的购物车分组；商家不存在时 merchantName/openStatus 为 null。 */
    public record CartGroup(
            Long merchantId,
            String merchantName,
            Integer openStatus,
            List<CartRow> items,
            int totalQuantity,
            BigDecimal totalAmount) {}

    /** 整个购物车；totalQuantity 是所有商品件数之和，用于顶部/角标。 */
    public record CartView(List<CartGroup> groups, int totalQuantity) {}

    public record AddResult(int count, Long cartItemId, Long productId, Integer quantity) {}

    public record CountView(int count) {}

    /**
     * 我的购物车：按商家分组，组内按加购时间倒序。
     * <p>
     * 商品与商家各一次批量查询，不按行循环查库；商家/商品被删时对应字段留 null，
     * 行本身仍返回，前端提示「已下架」并允许删除。
     */
    public CartView list(Long userId) {
        List<CartItem> rows = selectRows(userId);
        if (rows.isEmpty()) {
            return new CartView(List.of(), 0);
        }

        Map<Long, Product> products = loadProducts(rows);
        Map<Long, Merchant> merchants = loadMerchants(rows);
        Map<Long, List<CartItem>> byMerchant = groupByMerchant(rows);

        List<CartGroup> groups = new ArrayList<>(byMerchant.size());
        for (Map.Entry<Long, List<CartItem>> entry : byMerchant.entrySet()) {
            groups.add(toGroup(entry.getKey(), entry.getValue(), products, merchants));
        }
        return new CartView(groups, totalQuantityOf(rows));
    }

    /** 当前用户的购物车原始行：最近加购在前。 */
    private List<CartItem> selectRows(Long userId) {
        return cartItemMapper.selectList(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, userId)
                .orderByDesc(CartItem::getCreatedAt)
                .orderByDesc(CartItem::getId));
    }

    /** LinkedHashMap 保住「最近加购的商家在前」；groupingBy 默认 HashMap 会打乱顺序。 */
    private static Map<Long, List<CartItem>> groupByMerchant(List<CartItem> rows) {
        Map<Long, List<CartItem>> byMerchant = new LinkedHashMap<>();
        for (CartItem row : rows) {
            byMerchant.computeIfAbsent(row.getMerchantId(), ignored -> new ArrayList<>()).add(row);
        }
        return byMerchant;
    }

    /** 一个商家分组：商品信息来自批量查询，套餐被删时对应字段留 null，行本身仍返回。 */
    private static CartGroup toGroup(Long merchantId, List<CartItem> rows,
                                     Map<Long, Product> products, Map<Long, Merchant> merchants) {
        Merchant merchant = merchants.get(merchantId);
        List<CartRow> itemRows = new ArrayList<>(rows.size());
        int groupQuantity = 0;
        BigDecimal groupAmount = BigDecimal.ZERO;
        for (CartItem row : rows) {
            CartRow item = toRow(row, products.get(row.getProductId()));
            itemRows.add(item);
            groupQuantity += item.quantity();
            if (item.amount() != null) {
                groupAmount = groupAmount.add(item.amount());
            }
        }
        return new CartGroup(
                merchantId,
                merchant == null ? null : merchant.getName(),
                merchant == null ? null : merchant.getOpenStatus(),
                itemRows,
                groupQuantity,
                groupAmount.setScale(2, RoundingMode.HALF_UP));
    }

    private static CartRow toRow(CartItem row, Product product) {
        int quantity = quantityOf(row);
        BigDecimal price = product == null ? null : product.getSalePrice();
        return new CartRow(
                row.getId(),
                row.getProductId(),
                product == null ? null : product.getTitle(),
                price,
                quantity,
                amountOf(price, quantity),
                product == null ? null : product.getStock(),
                product == null ? 0 : product.getStatus());
    }

    /** 行金额 = 售价 × 数量，保留两位小数；商品被删、售价缺失时整行为 null。 */
    private static BigDecimal amountOf(BigDecimal price, int quantity) {
        return price == null ? null
                : price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
    }

    /** 所有商品的件数之和，用于购物车顶部/角标。 */
    private static int totalQuantityOf(List<CartItem> rows) {
        int total = 0;
        for (CartItem row : rows) {
            total += quantityOf(row);
        }
        return total;
    }

    /**
     * 加购：数量默认 1，同商品累加；只能加在售商品。
     * <p>
     * 商品所在商家从商品行取，不信任前端传的 merchant_id。
     * 累加后会再次点查，返回数据库里的最终数量（并发下可能被 LEAST 截到上限）。
     */
    @Transactional
    public AddResult add(Long userId, Long productId, Integer quantity) {
        int qty = normalizeQuantity(quantity);
        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }

        CartItem existing = cartItemMapper.selectOwned(userId, productId);
        if (existing != null && quantityOf(existing) + qty > maxQuantity) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "单个商品最多购买 " + maxQuantity + " 件");
        }

        cartItemMapper.insertOrAccumulate(userId, product.getMerchantId(), productId, qty, maxQuantity);
        CartItem row = cartItemMapper.selectOwned(userId, productId);
        int count = cartItemMapper.totalQuantity(userId);
        // 并发删除等极端情况下行可能已经不在；返回最终的 0，不抛 NPE
        return row == null
                ? new AddResult(count, null, productId, 0)
                : new AddResult(count, row.getId(), productId, quantityOf(row));
    }

    /**
     * 修改数量：1–上限；0 表示删除。
     * 只更新当前用户自己的行，没有这一行返回 NOT_FOUND（0 删除仍幂等）。
     */
    @Transactional
    public CountView updateQuantity(Long userId, Long productId, Integer quantity) {
        int qty = quantity == null ? 0 : quantity;
        if (qty < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "数量不能小于 0");
        }
        if (qty > maxQuantity) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "购买数量需在 1–" + maxQuantity + " 之间");
        }
        if (qty == 0) {
            cartItemMapper.delete(owned(userId, productId));
            return new CountView(cartItemMapper.totalQuantity(userId));
        }
        int rows = cartItemMapper.update(null, new LambdaUpdateWrapper<CartItem>()
                .eq(CartItem::getUserId, userId)
                .eq(CartItem::getProductId, productId)
                .set(CartItem::getQuantity, qty));
        if (rows == 0) {
            throw new BizException(ResultCode.NOT_FOUND, "购物车中没有该商品");
        }
        return new CountView(cartItemMapper.totalQuantity(userId));
    }

    /** 删除一个商品；没有这一行也返回成功（幂等）。 */
    public void remove(Long userId, Long productId) {
        if (productId == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少商品");
        }
        cartItemMapper.delete(owned(userId, productId));
    }

    /**
     * 清空购物车。传 merchantId 只清该商家（前端下单后按商家清），
     * 不传清空当前用户全部购物车；merchantId 非法一律 400，避免误清。
     */
    public void clear(Long userId, Long merchantId) {
        if (merchantId != null) {
            if (merchantId <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "商家不正确");
            }
            cartItemMapper.delete(new LambdaQueryWrapper<CartItem>()
                    .eq(CartItem::getUserId, userId)
                    .eq(CartItem::getMerchantId, merchantId));
            return;
        }
        cartItemMapper.delete(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, userId));
    }

    /** 角标：所有商品的件数之和。 */
    public CountView count(Long userId) {
        return new CountView(cartItemMapper.totalQuantity(userId));
    }

    private int normalizeQuantity(Integer quantity) {
        int qty = quantity == null ? 1 : quantity;
        if (qty < 1 || qty > maxQuantity) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "购买数量需在 1–" + maxQuantity + " 之间");
        }
        return qty;
    }

    private static int quantityOf(CartItem row) {
        return row.getQuantity() == null ? 0 : row.getQuantity();
    }

    private LambdaQueryWrapper<CartItem> owned(Long userId, Long productId) {
        return new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, userId)
                .eq(CartItem::getProductId, productId);
    }

    private Map<Long, Product> loadProducts(List<CartItem> rows) {
        Set<Long> ids = new HashSet<>();
        for (CartItem row : rows) {
            ids.add(row.getProductId());
        }
        Map<Long, Product> out = new HashMap<>();
        for (Product product : productMapper.selectBatchIds(ids)) {
            out.put(product.getId(), product);
        }
        return out;
    }

    private Map<Long, Merchant> loadMerchants(List<CartItem> rows) {
        Set<Long> ids = new HashSet<>();
        for (CartItem row : rows) {
            ids.add(row.getMerchantId());
        }
        Map<Long, Merchant> out = new HashMap<>();
        for (Merchant merchant : merchantMapper.selectBatchIds(ids)) {
            out.put(merchant.getId(), merchant);
        }
        return out;
    }
}
