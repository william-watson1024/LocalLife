package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.AdminOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderItemJson;
import com.locallife.order.support.OrderNoGenerator;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRefundMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    public static final String VOUCHER_USAGE_NOTE = "到店出示券码，由商户核销；每单限用一次，核销后不可退款。";
    /** 一次结算最多几行菜；和购物车行数上限对齐。 */
    public static final int MAX_CART_LINES = 20;

    private final OrderMapper orderMapper;
    private final ProductMapper productMapper;
    private final UserCouponMapper userCouponMapper;
    private final MerchantMapper merchantMapper;
    private final PaymentRefundMapper refundMapper;
    private final InventoryService inventoryService;
    private final OrderUserIndex orderUserIndex;
    private final OrderItemJson orderItemJson;
    private final ApplicationEventPublisher events;

    @Value("${order.pay-timeout-seconds:900}")
    private long payTimeoutSeconds;

    @Value("${order.max-quantity:9}")
    private int maxQuantity;

    public PageResult<Order> myOrders(Long userId, Integer status, PageQuery query) {
        Page<Order> page = orderMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(status != null, Order::getStatus, status)
                        // id 兜住同一毫秒创建的订单，翻页不重不漏
                        .orderByDesc(Order::getCreatedAt)
                        .orderByDesc(Order::getId));
        // 只给当前页补退款字段：原先是在整表结果上补，分页后没必要也没法一次拿全
        fillRefundStates(page.getRecords());
        fillItems(page.getRecords());
        return PageResult.of(page);
    }

    public Order detail(Long userId, String orderNo) {
        Order o = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(Order::getOrderNo, orderNo));
        if (o == null || !o.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        fillRefundState(o, findUserRefund(orderNo));
        return withItems(o);
    }

    /** 回填解析后的明细；旧单 items_json 为空时回退到 product_id/product_title/quantity。 */
    public Order withItems(Order order) {
        if (order != null) {
            order.setItems(orderItemJson.resolve(order));
        }
        return order;
    }

    private void fillItems(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return;
        }
        for (Order order : orders) {
            order.setItems(orderItemJson.resolve(order));
        }
    }

    public record OrderSearchItem(
            String orderNo, Integer status, String productTitle, String merchantName,
            Integer quantity, BigDecimal payAmount, LocalDateTime createdAt,
            LocalDateTime paidAt, LocalDateTime verifiedAt) {}

    public PageResult<OrderSearchItem> searchMyOrders(
            Long userId, Integer status, String keyword, String merchantName,
            LocalDateTime paidFrom, LocalDateTime paidTo, String sort, PageQuery query) {
        if (status != null && !List.of(10, 20, 30, 40, 50, 60, 70, 80).contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单状态不正确");
        }
        if (!"created".equals(sort) && !"paid".equals(sort)) {
            throw new BizException(ResultCode.PARAM_ERROR, "排序方式不正确");
        }
        if (paidFrom != null && paidTo != null && !paidFrom.isBefore(paidTo)) {
            throw new BizException(ResultCode.PARAM_ERROR, "支付时间范围不正确");
        }

        String kw = plainText(keyword);
        String mn = plainText(merchantName);

        // 商家在默认库、订单在分片库，join 会跨数据源。改成两段查：
        // 先用商家名换出 merchantId 列表（商家表很小），再在订单分片上过滤。
        List<Long> keywordMerchantIds = kw == null ? List.of() : merchantIdsMatching(kw);
        List<Long> filterMerchantIds = null;
        if (mn != null) {
            filterMerchantIds = merchantIdsMatching(mn);
            if (filterMerchantIds.isEmpty()) {
                return new PageResult<>(List.of(), 0, query.pageNo(), query.sizeNo(), false);
            }
        }

        boolean paidOrder = "paid".equals(sort);
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(status != null, Order::getStatus, status)
                .in(filterMerchantIds != null, Order::getMerchantId, filterMerchantIds)
                .ge(paidFrom != null, Order::getPaidAt, paidFrom)
                .lt(paidTo != null, Order::getPaidAt, paidTo)
                .isNotNull(paidOrder, Order::getPaidAt);
        if (kw != null) {
            wrapper.and(w -> {
                w.like(Order::getProductTitle, kw);
                if (!keywordMerchantIds.isEmpty()) {
                    w.or().in(Order::getMerchantId, keywordMerchantIds);
                }
            });
        }
        if (paidOrder) {
            wrapper.orderByDesc(Order::getPaidAt);
        }
        wrapper.orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId);

        Page<Order> page = orderMapper.selectPage(query.toPage(), wrapper);
        Map<Long, String> names = merchantNames(page.getRecords());

        Page<OrderSearchItem> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream().map(o -> toSearchItem(o, names)).toList());
        return PageResult.of(out);
    }

    private String plainText(String value) {
        if (!StringUtils.hasText(value)) return null;
        String text = value.trim();
        if (text.length() > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return text;
    }

    /** 按商家名换 id。商家表在默认库，不在分片范围内；加 cap 防止一次带出过多 id。 */
    private List<Long> merchantIdsMatching(String name) {
        return merchantMapper.selectList(new LambdaQueryWrapper<Merchant>()
                        .select(Merchant::getId)
                        .like(Merchant::getName, name)
                        .last("LIMIT 500"))
                .stream().map(Merchant::getId).toList();
    }

    private Map<Long, String> merchantNames(List<Order> orders) {
        if (orders == null || orders.isEmpty()) return Map.of();
        List<Long> ids = orders.stream().map(Order::getMerchantId).distinct().toList();
        return merchantMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName));
    }

    private OrderSearchItem toSearchItem(Order o, Map<Long, String> names) {
        return new OrderSearchItem(o.getOrderNo(), o.getStatus(), o.getProductTitle(),
                names.get(o.getMerchantId()), o.getQuantity(), o.getPayAmount(),
                o.getCreatedAt(), o.getPaidAt(), o.getVerifiedAt());
    }

    /**
     * 到店券。只认本人订单，状态不再是「已支付」时给出可读的业务错误。
     * <p>
     * 历史单可能没有券码（券码是后加的能力），这里如实返回 null 并留一条 warn，
     * 不回填、不伪造——前端会提示刷新重试，演示用新单即可。
     */
    public Voucher voucher(Long userId, String orderNo) {
        Order o = detail(userId, orderNo);
        int status = o.getStatus() == null ? 0 : o.getStatus();
        if (status == Order.WAIT_PAY) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单未支付");
        }
        if (status == Order.CANCELLED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已取消");
        }
        if (status == Order.TIMEOUT_CLOSED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已超时");
        }
        if (status == Order.ABNORMAL) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单异常");
        }
        if (status == Order.REFUNDING) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单退款中，券码已失效");
        }
        if (status == Order.REFUNDED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单已退款");
        }
        // 已核销的券仍要能看：用户到店用完，回来查记录、给店员看核销时间都靠它
        if (status != Order.PAID && status != Order.VERIFIED) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态不支持查看券码");
        }

        Merchant merchant = merchantMapper.selectById(o.getMerchantId());
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        if (!StringUtils.hasText(o.getVoucherCode())) {
            log.warn("[到店券] 已支付订单缺少券码 orderNo={}", orderNo);
        }

        return new Voucher(
                o.getOrderNo(),
                StringUtils.hasText(o.getVoucherCode()) ? o.getVoucherCode() : null,
                o.getStatus(),
                o.getPaidAt(),
                o.getVerifiedAt(),
                o.getProductTitle(),
                o.getQuantity(),
                o.getPayAmount(),
                merchant.getId(),
                merchant.getName(),
                merchant.getAddress(),
                merchant.getPhone(),
                merchant.getBusinessHours(),
                VOUCHER_USAGE_NOTE);
    }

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
     * 估算报价。规则与 {@link #create} 共用：数量范围、单价 × 数量、券的适用条件；
     * 区别只在于这里全是读操作，库存和券状态都不会被改写。
     * <p>
     * 券不可用时对外只说「优惠券不可用」，不区分不存在与非本人，避免拿券 id 试探归属；
     * 同时仍返回未用券的价格，让 Agent 能明确告诉用户这张券没抵扣。
     */
    public Quote quote(Long userId, Long productId, Integer quantity, Long userCouponId) {
        int qty = normalizeQuantity(quantity);

        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }
        Merchant merchant = merchantMapper.selectById(product.getMerchantId());
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }

        BigDecimal originalAmount = originalAmount(product, qty);
        BigDecimal discountAmount = BigDecimal.ZERO;
        boolean couponApplied = false;
        String couponReason = null;
        Long appliedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
            if (couponIssue(coupon, userId, product, originalAmount) == null) {
                couponApplied = true;
                discountAmount = coupon.getDiscountAmount().min(originalAmount);
                appliedCouponId = coupon.getId();
            } else {
                couponReason = "优惠券不可用";
            }
        }

        int availableStock = product.getStock() == null ? 0 : product.getStock();
        BigDecimal payAmount = originalAmount.subtract(discountAmount)
                .setScale(2, RoundingMode.HALF_UP);
        return new Quote(
                product.getId(),
                product.getTitle(),
                merchant.getId(),
                merchant.getName(),
                qty,
                originalAmount,
                discountAmount,
                payAmount,
                availableStock >= qty,
                availableStock,
                appliedCouponId,
                couponApplied,
                couponReason,
                true);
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
     *
     * @param orderNo 由调用方提前生成（含逻辑分片号），扣库存和落单用同一个号
     */
    @Transactional
    public Order create(Long userId, Long productId, Integer quantity, Long userCouponId,
                        String requestId, AmountSnapshot expected, String orderNo) {
        int qty = normalizeQuantity(quantity);

        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }

        BigDecimal originalAmount = originalAmount(product, qty);

        BigDecimal discountAmount = BigDecimal.ZERO;
        Long lockedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
            CouponIssue issue = couponIssue(coupon, userId, product, originalAmount);
            if (issue != null) {
                throw new BizException(ResultCode.BIZ_ERROR, couponMessage(issue, coupon));
            }
            if (userCouponMapper.lock(coupon.getId(), userId, orderNo) == 0) {
                throw new BizException(ResultCode.BIZ_ERROR, "优惠券刚被别的订单占用，请重新选择");
            }
            // 券不能把订单减成负数
            discountAmount = coupon.getDiscountAmount().min(originalAmount);
            lockedCouponId = coupon.getId();
        }

        BigDecimal payAmount = originalAmount.subtract(discountAmount)
                .setScale(2, RoundingMode.HALF_UP);
        // 在扣库存/锁券的同一事务里校验用户确认的金额；不一致时抛异常回滚库存和券
        requireExpectedAmounts(expected, originalAmount, discountAmount, payAmount);

        // 单菜品也写 items_json：库存回补/商家详情走同一套明细，旧单仍按摘要字段回退
        Order order = newOrder(userId, product.getMerchantId(), List.of(item(product, qty)),
                originalAmount, discountAmount, payAmount, lockedCouponId, requestId, orderNo);
        orderMapper.insert(order);
        // 事务提交后由 AdminOrderListener 写管理端全状态索引；写失败只记日志，不影响下单
        events.publishEvent(AdminOrderEvent.created(order));
        return order;
    }

    /**
     * 购物车报价。校验规则与 {@link #createCart} 共用：行数、数量、商品归属/上架、商家营业。
     * 只读，不扣库存、不锁券。券不可用时返回 couponApplied=false 和原价，不抛错。
     */
    public CartQuote quoteCart(Long userId, Long merchantId, List<CartLine> lines,
                               Long userCouponId) {
        List<CartLine> normalized = normalizeCartItems(lines);
        CartPricing pricing = priceCart(merchantId, normalized);

        BigDecimal originalAmount = pricing.originalAmount();
        BigDecimal discountAmount = BigDecimal.ZERO;
        boolean couponApplied = false;
        String couponReason = null;
        Long appliedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
            if (couponIssue(coupon, userId, merchantId, originalAmount) == null) {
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
        BigDecimal payAmount = originalAmount.subtract(discountAmount)
                .setScale(2, RoundingMode.HALF_UP);
        return new CartQuote(
                pricing.merchant().getId(),
                pricing.merchant().getName(),
                pricing.items(),
                originalAmount,
                discountAmount,
                payAmount,
                inStock,
                couponApplied,
                couponReason,
                appliedCouponId);
    }

    /**
     * 购物车落单：一组同一商家的菜生成一张订单。
     * <p>
     * 与单菜品 {@link #create} 相同，库存不在这里扣；订单与券在同一个分片库里原子。
     * 金额在事务里按当前商品重新计算，并和用户确认的快照比对，防止报价后改价。
     */
    @Transactional
    public Order createCart(Long userId, Long merchantId, List<CartLine> lines, Long userCouponId,
                            String requestId, AmountSnapshot expected, String orderNo) {
        List<CartLine> normalized = normalizeCartItems(lines);
        CartPricing pricing = priceCart(merchantId, normalized);
        BigDecimal originalAmount = pricing.originalAmount();

        BigDecimal discountAmount = BigDecimal.ZERO;
        Long lockedCouponId = null;

        if (userCouponId != null) {
            UserCoupon coupon = userCouponMapper.selectOwned(userId, userCouponId);
            CouponIssue issue = couponIssue(coupon, userId, merchantId, originalAmount);
            if (issue != null) {
                throw new BizException(ResultCode.BIZ_ERROR, couponMessage(issue, coupon));
            }
            if (userCouponMapper.lock(coupon.getId(), userId, orderNo) == 0) {
                throw new BizException(ResultCode.BIZ_ERROR, "优惠券刚被别的订单占用，请重新选择");
            }
            // 券不能把订单减成负数
            discountAmount = coupon.getDiscountAmount().min(originalAmount);
            lockedCouponId = coupon.getId();
        }

        BigDecimal payAmount = originalAmount.subtract(discountAmount)
                .setScale(2, RoundingMode.HALF_UP);
        requireExpectedAmounts(expected, originalAmount, discountAmount, payAmount);

        Order order = newOrder(userId, merchantId, pricing.items(), originalAmount,
                discountAmount, payAmount, lockedCouponId, requestId, orderNo);
        orderMapper.insert(order);
        // 购物车与单菜品走同一条事件：管理端索引按 order_no upsert，重复事件不会多行
        events.publishEvent(AdminOrderEvent.created(order));
        return order;
    }

    /**
     * 校验并在下单前确认这组菜可以结算（商品存在/上架、属于该商家、商家营业）。
     * {@code OrderCreateService} 在扣库存前先调一次，避免扣到一半才发现跨商家或店铺停业。
     */
    public void requireCartSellable(Long merchantId, List<CartLine> normalizedLines) {
        priceCart(merchantId, normalizedLines);
    }

    /**
     * 归一化购物车结算行：非空、最多 {@value #MAX_CART_LINES} 行、商品不重复、
     * 数量在 1–{@code order.max-quantity} 之间。保持请求里的顺序（明细和摘要按用户选择展示），
     * 扣库存时由调用方另排成 productId 升序，避免并发订单以相反顺序锁商品行。
     */
    public List<CartLine> normalizeCartItems(List<CartLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择商品");
        }
        if (lines.size() > MAX_CART_LINES) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "一次最多结算 " + MAX_CART_LINES + " 件商品");
        }
        Set<Long> seen = new HashSet<>();
        List<CartLine> normalized = new ArrayList<>(lines.size());
        for (CartLine line : lines) {
            if (line == null || line.productId() == null) {
                throw new BizException(ResultCode.PARAM_ERROR, "缺少商品");
            }
            if (!seen.add(line.productId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "商品重复，请合并数量");
            }
            normalized.add(new CartLine(line.productId(), normalizeQuantity(line.quantity())));
        }
        return normalized;
    }

    /**
     * 校验用户确认的金额与当前计算金额一致。expected 为空时跳过校验；只校验非空字段。
     */
    public static void requireExpectedAmounts(AmountSnapshot expected, BigDecimal originalAmount,
                                              BigDecimal discountAmount, BigDecimal payAmount) {
        if (expected == null) {
            return;
        }
        requireSameAmount(expected.originalAmount(), originalAmount, "价格已变化，请重新确认");
        requireSameAmount(expected.discountAmount(), discountAmount, "优惠已变化，请重新确认");
        requireSameAmount(expected.payAmount(), payAmount, "价格已变化，请重新确认");
    }

    private static void requireSameAmount(BigDecimal expected, BigDecimal actual, String message) {
        if (expected != null && (actual == null || expected.compareTo(actual) != 0)) {
            throw new BizException(ResultCode.BIZ_ERROR, message);
        }
    }

    public int normalizeQuantity(Integer quantity) {
        int qty = quantity == null ? 1 : quantity;
        if (qty < 1 || qty > maxQuantity) {
            throw new BizException(ResultCode.PARAM_ERROR, "购买数量需在 1–" + maxQuantity + " 之间");
        }
        return qty;
    }

    /** 购物车价格计算结果的内部快照：商家、明细、总额和商品行（算库存用）。 */
    private record CartPricing(Merchant merchant, List<OrderItem> items,
                               BigDecimal originalAmount, Map<Long, Product> products) {}

    /**
     * 读取商家和商品，校验归属/上架/营业，按当前售价生成明细。
     * 下单和报价共用，保证两边对「能不能买」的判断一致。
     */
    private CartPricing priceCart(Long merchantId, List<CartLine> lines) {
        if (merchantId == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少商家");
        }
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        if (merchant.getStatus() == null || merchant.getStatus() != 1
                || merchant.getOpenStatus() == null || merchant.getOpenStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "商家暂停营业");
        }

        List<Long> productIds = lines.stream().map(CartLine::productId).toList();
        Map<Long, Product> products = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));

        List<OrderItem> items = new ArrayList<>(lines.size());
        BigDecimal originalAmount = BigDecimal.ZERO;
        for (CartLine line : lines) {
            Product product = products.get(line.productId());
            if (product == null || product.getStatus() == null || product.getStatus() != 1) {
                throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
            }
            if (!merchantId.equals(product.getMerchantId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "商品不属于该商家，请按商家分别结算");
            }
            OrderItem item = item(product, line.quantity());
            items.add(item);
            originalAmount = originalAmount.add(item.amount());
        }
        return new CartPricing(merchant, List.copyOf(items),
                originalAmount.setScale(2, RoundingMode.HALF_UP), products);
    }

    /** 组装订单行：汇总字段取第一件/总数量，明细写 items_json。 */
    private Order newOrder(Long userId, Long merchantId, List<OrderItem> items,
                           BigDecimal originalAmount, BigDecimal discountAmount,
                           BigDecimal payAmount, Long userCouponId, String requestId,
                           String orderNo) {
        if (items == null || items.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择商品");
        }
        int totalQuantity = items.stream().mapToInt(OrderItem::quantity).sum();
        OrderItem first = items.get(0);

        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setMerchantId(merchantId);
        order.setProductId(first.productId());
        order.setProductTitle(summary(first.productTitle(), items.size(), totalQuantity));
        order.setQuantity(totalQuantity);
        order.setItemsJson(orderItemJson.write(items));
        order.setItems(items);
        order.setOriginalAmount(originalAmount);
        order.setDiscountAmount(discountAmount);
        order.setPayAmount(payAmount);
        order.setUserCouponId(userCouponId);
        // 兜底：即使绕过 OrderCreateService 直接调用，也保证落库的是 canonical requestId
        CanonicalId canonicalRequestId = CanonicalIds.optional(requestId, "requestId");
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

    /** 单件明细：价格与金额都按下单时的商品售价计算。 */
    private OrderItem item(Product product, int quantity) {
        BigDecimal amount = product.getSalePrice()
                .multiply(BigDecimal.valueOf(quantity))
                .setScale(2, RoundingMode.HALF_UP);
        return new OrderItem(product.getId(), product.getTitle(),
                product.getSalePrice(), quantity, amount);
    }

    private BigDecimal originalAmount(Product product, int quantity) {
        return product.getSalePrice()
                .multiply(BigDecimal.valueOf(quantity))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /** 券不可用的原因；null 表示可用。下单和报价共用同一套判定顺序。 */
    private enum CouponIssue {
        MISSING,
        NOT_OWNER,
        NOT_UNUSED,
        EXPIRED,
        MERCHANT_MISMATCH,
        BELOW_THRESHOLD
    }

    /**
     * 单菜品路径的券判定：商家取自商品，行为与改造前一致。
     * 购物车路径直接传 merchantId，复用同一套规则。
     */
    private CouponIssue couponIssue(UserCoupon coupon, Long userId, Product product,
                                    BigDecimal originalAmount) {
        return couponIssue(coupon, userId, product.getMerchantId(), originalAmount);
    }

    /**
     * 校验券能否用于这笔订单。单菜品路径的商家取自商品，购物车路径直接传结算商家，
     * 两条路径共用同一套规则，避免平台券只通了一条路。
     */
    private CouponIssue couponIssue(UserCoupon coupon, Long userId, Long merchantId,
                                    BigDecimal originalAmount) {
        if (coupon == null) {
            return CouponIssue.MISSING;
        }
        if (!coupon.getUserId().equals(userId)) {
            return CouponIssue.NOT_OWNER;
        }
        if (coupon.getStatus() == null || coupon.getStatus() != 0) {
            return CouponIssue.NOT_UNUSED;
        }
        if (coupon.getExpireAt() == null || coupon.getExpireAt().isBefore(LocalDateTime.now())) {
            return CouponIssue.EXPIRED;
        }
        if (!appliesToMerchant(coupon, merchantId)) {
            return CouponIssue.MERCHANT_MISMATCH;
        }
        if (coupon.getThresholdAmount() != null
                && coupon.getThresholdAmount().compareTo(originalAmount) > 0) {
            return CouponIssue.BELOW_THRESHOLD;
        }
        return null;
    }

    /**
     * 券是否适用于订单商家：平台券（{@code user_coupon.merchant_id} 为 NULL）适用于任意商家，
     * 商家券仍必须与订单商家一致。单菜品和购物车两条下单路径都走这里。
     */
    private static boolean appliesToMerchant(UserCoupon coupon, Long merchantId) {
        return coupon.getMerchantId() == null || coupon.getMerchantId().equals(merchantId);
    }

    /**
     * 下单侧的券错误文案。不存在与不是本人统一成「优惠券不可用」，
     * 不让调用方靠错误信息区分「这张券不存在」和「这张券是别人的」。
     */
    private String couponMessage(CouponIssue issue, UserCoupon coupon) {
        return switch (issue) {
            case MISSING, NOT_OWNER -> "优惠券不可用";
            case NOT_UNUSED -> "优惠券已被使用或已锁定";
            case EXPIRED -> "优惠券已过期";
            case MERCHANT_MISMATCH -> "该券不适用于此商家";
            case BELOW_THRESHOLD -> "未满 " + coupon.getThresholdAmount() + " 元，无法使用该券";
        };
    }

    /** 取消：条件更新做守卫，影响行数为 0 就是状态不允许 */
    @Transactional
    public void cancel(Long userId, String orderNo) {
        Order o = detail(userId, orderNo);
        if (!close(o, Order.CANCELLED, false)) {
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

    /** 列表一次批量取退款状态，避免每张订单各查一次。 */
    private void fillRefundStates(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return;
        }
        List<String> orderNos = orders.stream().map(Order::getOrderNo).toList();
        List<PaymentRefund> refunds = refundMapper.selectList(new LambdaQueryWrapper<PaymentRefund>()
                .in(PaymentRefund::getOrderNo, orderNos)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId));
        Map<String, PaymentRefund> latestByOrder = new HashMap<>();
        for (PaymentRefund refund : refunds) {
            latestByOrder.putIfAbsent(refund.getOrderNo(), refund);
        }
        for (Order order : orders) {
            fillRefundState(order, latestByOrder.get(order.getOrderNo()));
        }
    }

    private void fillRefundState(Order order, PaymentRefund refund) {
        if (order == null || refund == null) {
            return;
        }
        order.setRefundStatus(refund.getStatus());
        order.setRefundReason(refund.getReason());
        order.setRefundedAt(refund.getRefundedAt());
        order.setRefundLastError(refund.getLastError());
    }

    private PaymentRefund findUserRefund(String orderNo) {
        return refundMapper.selectOne(new LambdaQueryWrapper<PaymentRefund>()
                .eq(PaymentRefund::getOrderNo, orderNo)
                .eq(PaymentRefund::getReason, PaymentRefund.REASON_USER_CANCEL)
                .orderByDesc(PaymentRefund::getId)
                .last("LIMIT 1"));
    }
}
