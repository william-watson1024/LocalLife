package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.OrderItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 订单计价服务（{@link OrderPricingService}）的直接单元测试。
 * <p>
 * 计价规则是报价和落单共用的：数量边界、购物车行校验、金额舍入、券结论、用户确认金额校验，
 * 任一处漂移都会造成「报价一个价、下单另一个价」。这里只测本类自己的判断，
 * 商品/商家读取与券判定都用 mock 代替，不启动 Spring、不连数据库，也不重复
 * {@code OrderCreateTest} 已经覆盖的库存/券落库事务。
 * <p>
 * 金额一律按当前实现断言：{@code payAmount} 不做 0 下限钳制，负数照实记录，
 * 钳制发生在 {@link OrderCouponService} 的券抵扣 {@code min(originalAmount)} 上。
 */
@ExtendWith(MockitoExtension.class)
class OrderPricingServiceTest {

    private static final Long USER_ID = 11L;
    private static final Long MERCHANT_ID = 5L;
    private static final String MERCHANT_NAME = "老王餐厅";
    private static final Long PRODUCT_ID = 101L;
    private static final String PRODUCT_TITLE = "双人套餐";
    private static final BigDecimal SALE_PRICE = new BigDecimal("30.00");
    private static final Long COUPON_ID = 9001L;
    private static final int DEFAULT_MAX_QUANTITY = 9;
    private static final int DEFAULT_STOCK = 10;
    private static final int MAX_CART_LINES = OrderService.MAX_CART_LINES;
    private static final String PRICE_CHANGED = "价格已变化，请重新确认";
    private static final String DISCOUNT_CHANGED = "优惠已变化，请重新确认";

    @Mock private OrderProductCatalog productCatalog;
    @Mock private OrderCouponService couponService;

    @InjectMocks private OrderPricingService pricingService;

    @BeforeEach
    void setUp() {
        // maxQuantity 来自 @Value("${order.max-quantity:9}")，单测不启 Spring，按配置默认值注入。
        ReflectionTestUtils.setField(pricingService, "maxQuantity", DEFAULT_MAX_QUANTITY);
    }

    // ------------------------------------------------------------ normalizeQuantity

    @ParameterizedTest(name = "quantity={0} → {1}")
    @MethodSource("validQuantities")
    @DisplayName("N-1 合法数量原样返回：null 按 1 件，1 与上限 9 都是闭区间端点")
    void normalizeQuantityKeepsValidValues(Integer quantity, int expected) {
        assertEquals(expected, pricingService.normalizeQuantity(quantity));
    }

    @ParameterizedTest(name = "quantity={0}")
    @ValueSource(ints = {0, -1, -9, DEFAULT_MAX_QUANTITY + 1, Integer.MAX_VALUE})
    @DisplayName("N-2 越界数量（0、负数、超上限）：PARAM_ERROR，文案带当前上限")
    void normalizeQuantityRejectsOutOfRange(int quantity) {
        assertQuantityError(() -> pricingService.normalizeQuantity(quantity), DEFAULT_MAX_QUANTITY);
    }

    @Test
    @DisplayName("N-3 上限取 order.max-quantity：改成 3 后 3 放行、4 拒绝，文案跟着变")
    void normalizeQuantityUsesConfiguredMax() {
        ReflectionTestUtils.setField(pricingService, "maxQuantity", 3);

        assertAll(
                () -> assertEquals(3, pricingService.normalizeQuantity(3)),
                () -> assertQuantityError(() -> pricingService.normalizeQuantity(4), 3));
    }

    static Stream<Arguments> validQuantities() {
        return Stream.of(
                Arguments.of(null, 1),
                Arguments.of(1, 1),
                Arguments.of(5, 5),
                Arguments.of(DEFAULT_MAX_QUANTITY, DEFAULT_MAX_QUANTITY));
    }

    // ---------------------------------------------------------------- payAmount

    @ParameterizedTest(name = "{0} - {1} = {2}")
    @MethodSource("payAmountCases")
    @DisplayName("M-1 实付 = 原价 - 优惠：统一保留 2 位小数并按 HALF_UP 舍入")
    void payAmountRoundsToCent(String original, String discount, String expected) {
        BigDecimal pay = pricingService.payAmount(new BigDecimal(original), new BigDecimal(discount));

        assertEquals(new BigDecimal(expected), pay);
        assertEquals(2, pay.scale(), "实付金额必须固定 2 位小数");
    }

    @Test
    @DisplayName("M-2 优惠大于原价：当前实现直接相减为负数，本类不做 0 下限钳制（钳制在券层 min(originalAmount)）")
    void payAmountAllowsNegativeWhenDiscountExceedsOriginal() {
        BigDecimal pay = pricingService.payAmount(new BigDecimal("10.00"), new BigDecimal("12.50"));

        assertEquals(new BigDecimal("-2.50"), pay);
        assertTrue(pay.signum() < 0, "按当前实现如实记录负数，不臆造业务修正");
    }

    static Stream<Arguments> payAmountCases() {
        return Stream.of(
                Arguments.of("100.00", "20.00", "80.00"),
                Arguments.of("30.00", "0.00", "30.00"),
                Arguments.of("0.00", "0.00", "0.00"),
                Arguments.of("100", "20.5", "79.50"),
                // 16.655 落分：第三位是 5，HALF_UP 进位到 16.66
                Arguments.of("19.99", "3.335", "16.66"),
                // 恰好半分进位 / 不足半分舍去
                Arguments.of("0.005", "0.00", "0.01"),
                Arguments.of("0.004", "0.00", "0.00"));
    }

    // ----------------------------------------------------- requireExpectedAmounts

    @Test
    @DisplayName("E-1 expected 为 null：整段跳过校验，实际金额为 null 也不抛")
    void requireExpectedAmountsSkipsWhenExpectedMissing() {
        assertDoesNotThrow(() -> OrderPricingService.requireExpectedAmounts(null, null, null, null));
        assertDoesNotThrow(() -> OrderPricingService.requireExpectedAmounts(null,
                new BigDecimal("100.00"), new BigDecimal("20.00"), new BigDecimal("80.00")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptedAmountSnapshots")
    @DisplayName("E-2 金额校验放行：全匹配、标度不同但数值相等、expected 字段为 null 时跳过")
    void requireExpectedAmountsAcceptsSnapshot(String label, OrderService.AmountSnapshot expected,
                                               BigDecimal original, BigDecimal discount, BigDecimal pay) {
        assertDoesNotThrow(() -> OrderPricingService.requireExpectedAmounts(expected, original, discount, pay));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedAmountSnapshots")
    @DisplayName("E-3 金额校验拦截：原价/优惠/实付任一不符即 BIZ_ERROR，按 原价→优惠→实付 顺序报第一条")
    void requireExpectedAmountsRejectsSnapshot(String label, OrderService.AmountSnapshot expected,
                                               BigDecimal original, BigDecimal discount, BigDecimal pay,
                                               String message) {
        assertBizError(ResultCode.BIZ_ERROR, message,
                () -> OrderPricingService.requireExpectedAmounts(expected, original, discount, pay));
    }

    static Stream<Arguments> acceptedAmountSnapshots() {
        return Stream.of(
                Arguments.of("三项全等", snapshot("100.00", "20.00", "80.00"),
                        new BigDecimal("100.00"), new BigDecimal("20.00"), new BigDecimal("80.00")),
                Arguments.of("标度不同但 compareTo 相等（100.0 / 20 / 80.000）",
                        snapshot("100.0", "20", "80.000"),
                        new BigDecimal("100.00"), new BigDecimal("20.00"), new BigDecimal("80.00")),
                Arguments.of("expected 三字段全 null：全部跳过比较", snapshot(null, null, null),
                        new BigDecimal("999.00"), new BigDecimal("0.00"), new BigDecimal("999.00")),
                Arguments.of("expected 只填实付：原价与优惠不参与比较", snapshot(null, null, "80.00"),
                        new BigDecimal("999.00"), new BigDecimal("0.00"), new BigDecimal("80.00")));
    }

    static Stream<Arguments> rejectedAmountSnapshots() {
        return Stream.of(
                Arguments.of("原价不符", snapshot("101.00", "20.00", "80.00"),
                        new BigDecimal("100.00"), new BigDecimal("20.00"), new BigDecimal("80.00"), PRICE_CHANGED),
                Arguments.of("优惠不符", snapshot("100.00", "21.00", "80.00"),
                        new BigDecimal("100.00"), new BigDecimal("20.00"), new BigDecimal("80.00"), DISCOUNT_CHANGED),
                Arguments.of("实付不符", snapshot("100.00", "20.00", "80.01"),
                        new BigDecimal("100.00"), new BigDecimal("20.00"), new BigDecimal("80.00"), PRICE_CHANGED),
                Arguments.of("原价与优惠同时不符：先报原价", snapshot("100.00", "20.00", "80.00"),
                        new BigDecimal("101.00"), new BigDecimal("21.00"), new BigDecimal("80.00"), PRICE_CHANGED),
                Arguments.of("实付为 null 而 expected 有值", snapshot(null, null, "80.00"),
                        new BigDecimal("100.00"), new BigDecimal("20.00"), null, PRICE_CHANGED));
    }

    // --------------------------------------------------------- normalizeCartItems

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedCarts")
    @DisplayName("C-1 非法购物车：空/null 列表、超行数、null 行、null 商品、重复商品、数量越界都拒绝")
    void normalizeCartItemsRejectsInvalid(String label, List<OrderService.CartLine> lines,
                                          int maxQuantity, String message) {
        ReflectionTestUtils.setField(pricingService, "maxQuantity", maxQuantity);

        assertBizError(ResultCode.PARAM_ERROR, message, () -> pricingService.normalizeCartItems(lines));
    }

    @Test
    @DisplayName("C-2 合法购物车：保持请求顺序、null 数量补 1，返回新列表且不改写入参")
    void normalizeCartItemsKeepsOrderAndDefaults() {
        OrderService.CartLine first = line(3L, 2);
        OrderService.CartLine second = line(1L, null);
        OrderService.CartLine third = line(2L, DEFAULT_MAX_QUANTITY);
        List<OrderService.CartLine> requested = new ArrayList<>(List.of(first, second, third));

        List<OrderService.CartLine> normalized = pricingService.normalizeCartItems(requested);

        assertEquals(List.of(line(3L, 2), line(1L, 1), line(2L, DEFAULT_MAX_QUANTITY)), normalized,
                "明细与摘要按用户选择展示，顺序不能重排");
        assertNotSame(requested, normalized, "返回新列表，避免调用方后续改写入参");
        assertEquals(List.of(first, second, third), requested, "入参不应被改写");
        assertNull(requested.get(1).quantity(), "归一化只作用于返回值，不污染请求对象");
    }

    @Test
    @DisplayName("C-3 行数上限是闭区间：正好 20 行放行")
    void normalizeCartItemsAcceptsMaxLineCount() {
        assertEquals(MAX_CART_LINES,
                pricingService.normalizeCartItems(cartLines(MAX_CART_LINES)).size());
    }

    @Test
    @DisplayName("C-4 校验顺序：同一行先判重复再判数量，跨行按请求顺序逐行处理")
    void normalizeCartItemsChecksDuplicateBeforeQuantity() {
        assertBizError(ResultCode.PARAM_ERROR, "商品重复，请合并数量",
                () -> pricingService.normalizeCartItems(List.of(line(1L, 1), line(1L, 0))));
        assertBizError(ResultCode.PARAM_ERROR, quantityMessage(DEFAULT_MAX_QUANTITY),
                () -> pricingService.normalizeCartItems(List.of(line(1L, 0), line(1L, 2))));
    }

    static Stream<Arguments> rejectedCarts() {
        return Stream.of(
                Arguments.of("null 列表", null, DEFAULT_MAX_QUANTITY, "请选择商品"),
                Arguments.of("空列表", List.of(), DEFAULT_MAX_QUANTITY, "请选择商品"),
                Arguments.of("超过 20 行", cartLines(MAX_CART_LINES + 1), DEFAULT_MAX_QUANTITY,
                        "一次最多结算 " + MAX_CART_LINES + " 件商品"),
                Arguments.of("null 行", Arrays.asList(line(1L, 1), null), DEFAULT_MAX_QUANTITY, "缺少商品"),
                Arguments.of("null 商品 id", List.of(new OrderService.CartLine(null, 1)),
                        DEFAULT_MAX_QUANTITY, "缺少商品"),
                Arguments.of("重复商品", List.of(line(1L, 1), line(2L, 1), line(1L, 1)),
                        DEFAULT_MAX_QUANTITY, "商品重复，请合并数量"),
                Arguments.of("数量为 0", List.of(line(1L, 0)), DEFAULT_MAX_QUANTITY,
                        quantityMessage(DEFAULT_MAX_QUANTITY)),
                Arguments.of("数量超上限", List.of(line(1L, DEFAULT_MAX_QUANTITY + 1)), DEFAULT_MAX_QUANTITY,
                        quantityMessage(DEFAULT_MAX_QUANTITY)),
                Arguments.of("配置上限更小（2）时 3 件被拒", List.of(line(1L, 3)), 2, quantityMessage(2)));
    }

    // --------------------------------------------------------------- priceSingle

    @ParameterizedTest(name = "quantity={0} → {1} 件 / 原价 {2}")
    @MethodSource("singlePricingQuantities")
    @DisplayName("S-1 单菜品定价：数量 × 当前售价生成明细，原价等于明细金额，merchantId 取商品上的商家")
    void priceSingleBuildsPricing(Integer quantity, int expectedQuantity, String expectedAmount) {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(DEFAULT_STOCK, true));

        OrderPricingService.SinglePricing pricing = pricingService.priceSingle(PRODUCT_ID, quantity);

        assertAll(
                () -> assertEquals(MERCHANT_ID, pricing.merchantId()),
                () -> assertEquals(new OrderItem(PRODUCT_ID, PRODUCT_TITLE, SALE_PRICE, expectedQuantity,
                        new BigDecimal(expectedAmount)), pricing.item()),
                () -> assertEquals(new BigDecimal(expectedAmount), pricing.originalAmount()),
                () -> assertEquals(pricing.item().amount(), pricing.originalAmount(),
                        "单菜品路径的原价必须就是明细金额，不能两处各算一遍"));
        verifyNoInteractions(couponService);
    }

    @Test
    @DisplayName("S-2 分位 HALF_UP：售价 0.005 × 3 = 0.015 → 0.02，单价保留未舍入的售价快照")
    void priceSingleRoundsAmountButKeepsSalePrice() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offerWithPrice("0.005", DEFAULT_STOCK));

        OrderPricingService.SinglePricing pricing = pricingService.priceSingle(PRODUCT_ID, 3);

        assertAll(
                () -> assertEquals(new BigDecimal("0.02"), pricing.item().amount()),
                () -> assertEquals(new BigDecimal("0.02"), pricing.originalAmount()),
                () -> assertEquals(0, new BigDecimal("0.005").compareTo(pricing.item().price()),
                        () -> "单价应为商品售价原值，舍入只发生在金额上：" + pricing.item().price()));
    }

    @Test
    @DisplayName("S-3 数量先校验：越界数量不读商品，避免为非法请求打库")
    void priceSingleRejectsQuantityBeforeReadingCatalog() {
        assertQuantityError(() -> pricingService.priceSingle(PRODUCT_ID, 0), DEFAULT_MAX_QUANTITY);

        verifyNoInteractions(productCatalog);
    }

    @Test
    @DisplayName("S-4 商品下架由 catalog 判定：NOT_FOUND 原样上抛，不吞异常也不补算价格")
    void priceSinglePropagatesCatalogError() {
        when(productCatalog.requireOnSale(PRODUCT_ID))
                .thenThrow(new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架"));

        assertBizError(ResultCode.NOT_FOUND, "套餐不存在或已下架",
                () -> pricingService.priceSingle(PRODUCT_ID, 1));

        verifyNoInteractions(couponService);
    }

    static Stream<Arguments> singlePricingQuantities() {
        return Stream.of(
                Arguments.of(null, 1, "30.00"),
                Arguments.of(1, 1, "30.00"),
                Arguments.of(DEFAULT_MAX_QUANTITY, DEFAULT_MAX_QUANTITY, "270.00"));
    }

    // -------------------------------------------------------------------- quote

    @Test
    @DisplayName("Q-1 单菜品报价：14 个字段全量映射，商品与券按 用户/商家/原价 传参")
    void quoteMapsFullSnapshot() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(7, true));
        when(couponService.evaluate(USER_ID, COUPON_ID, MERCHANT_ID, new BigDecimal("60.00")))
                .thenReturn(selection(COUPON_ID, "20.00", true, null));

        OrderService.Quote quote = pricingService.quote(USER_ID, PRODUCT_ID, 2, COUPON_ID);

        assertEquals(new OrderService.Quote(PRODUCT_ID, PRODUCT_TITLE, MERCHANT_ID, MERCHANT_NAME, 2,
                new BigDecimal("60.00"), new BigDecimal("20.00"), new BigDecimal("40.00"),
                true, 7, COUPON_ID, true, null, true), quote);
        verify(productCatalog).requireOnSale(PRODUCT_ID);
        verify(couponService).evaluate(USER_ID, COUPON_ID, MERCHANT_ID, new BigDecimal("60.00"));
    }

    @Test
    @DisplayName("Q-2 不带券：券判定收到 null 券 id，实付等于原价，couponApplied=false")
    void quoteWithoutCouponKeepsOriginalPrice() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(DEFAULT_STOCK, true));
        when(couponService.evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal("30.00")))
                .thenReturn(selection(null, "0.00", false, null));

        OrderService.Quote quote = pricingService.quote(USER_ID, PRODUCT_ID, 1, null);

        assertAll(
                () -> assertEquals(new BigDecimal("30.00"), quote.payAmount()),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(quote.discountAmount())),
                () -> assertNull(quote.userCouponId()),
                () -> assertFalse(quote.couponApplied()),
                () -> assertNull(quote.couponReason(), "没用券时不应有原因话术"));
    }

    @Test
    @DisplayName("Q-3 商家不存在：NOT_FOUND「商家不存在」，不进入券判定")
    void quoteRejectsMissingMerchant() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(DEFAULT_STOCK, false));

        assertBizError(ResultCode.NOT_FOUND, "商家不存在",
                () -> pricingService.quote(USER_ID, PRODUCT_ID, 1, COUPON_ID));

        verifyNoInteractions(couponService);
    }

    @Test
    @DisplayName("Q-4 库存不足：报价照样给金额，只把 inStock 置 false 并带上真实库存")
    void quoteMarksInsufficientStock() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(1, true));
        when(couponService.evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal("60.00")))
                .thenReturn(selection(null, "0.00", false, null));

        OrderService.Quote quote = pricingService.quote(USER_ID, PRODUCT_ID, 2, null);

        assertAll(
                () -> assertFalse(quote.inStock(), "库存 1 件买 2 件：报价可见但标记不够卖"),
                () -> assertEquals(1, quote.availableStock()),
                () -> assertEquals(new BigDecimal("60.00"), quote.originalAmount()),
                () -> assertEquals(new BigDecimal("60.00"), quote.payAmount()),
                () -> assertEquals(2, quote.quantity()));
    }

    @Test
    @DisplayName("Q-5 券不可用不抛错：统一话术 + 原价，不返回券 id，避免拿券 id 试探归属")
    void quoteKeepsOriginalPriceWhenCouponUnavailable() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(DEFAULT_STOCK, true));
        when(couponService.evaluate(USER_ID, COUPON_ID, MERCHANT_ID, new BigDecimal("30.00")))
                .thenReturn(selection(null, "0.00", false, "优惠券不可用"));

        OrderService.Quote quote = pricingService.quote(USER_ID, PRODUCT_ID, 1, COUPON_ID);

        assertAll(
                () -> assertFalse(quote.couponApplied()),
                () -> assertEquals("优惠券不可用", quote.couponReason()),
                () -> assertNull(quote.userCouponId()),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(quote.discountAmount())),
                () -> assertEquals(new BigDecimal("30.00"), quote.payAmount()));
    }

    @ParameterizedTest(name = "quantity={0} → {1} 件 / 原价 {2}")
    @MethodSource("quotedQuantities")
    @DisplayName("Q-6 报价数量：null 按 1 件，多件按单价 × 数量，券按该原价判定")
    void quotePricesQuantity(Integer quantity, int expectedQuantity, String expectedAmount) {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offer(DEFAULT_STOCK, true));
        when(couponService.evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal(expectedAmount)))
                .thenReturn(selection(null, "0.00", false, null));

        OrderService.Quote quote = pricingService.quote(USER_ID, PRODUCT_ID, quantity, null);

        assertEquals(expectedQuantity, quote.quantity());
        assertEquals(new BigDecimal(expectedAmount), quote.originalAmount());
        verify(couponService).evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal(expectedAmount));
    }

    @Test
    @DisplayName("Q-7 数量越界：PARAM_ERROR，商品与券都不查")
    void quoteRejectsQuantityBeforeReadingCatalog() {
        assertQuantityError(() -> pricingService.quote(USER_ID, PRODUCT_ID, 0, null), DEFAULT_MAX_QUANTITY);

        verifyNoInteractions(productCatalog, couponService);
    }

    @Test
    @DisplayName("Q-8 报价与落单共用舍入：0.005 × 3 的报价原价与 priceSingle 一样是 0.02")
    void quoteUsesSameRoundingAsPriceSingle() {
        when(productCatalog.requireOnSale(PRODUCT_ID)).thenReturn(offerWithPrice("0.005", DEFAULT_STOCK));
        when(couponService.evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal("0.02")))
                .thenReturn(selection(null, "0.00", false, null));

        OrderService.Quote quote = pricingService.quote(USER_ID, PRODUCT_ID, 3, null);

        assertAll(
                () -> assertEquals(new BigDecimal("0.02"), quote.originalAmount()),
                () -> assertEquals(new BigDecimal("0.02"), quote.payAmount()));
    }

    static Stream<Arguments> quotedQuantities() {
        return Stream.of(
                Arguments.of(null, 1, "30.00"),
                Arguments.of(3, 3, "90.00"));
    }

    // ---------------------------------------------------------------- quoteCart

    @Test
    @DisplayName("G-1 购物车报价：按商家取整单快照，券抵扣 20 后付 70，字段全量映射并断言调用参数")
    void quoteCartMapsFullSnapshot() {
        List<OrderItem> items = List.of(
                new OrderItem(PRODUCT_ID, PRODUCT_TITLE, SALE_PRICE, 2, new BigDecimal("60.00")),
                new OrderItem(102L, "酸梅汤", new BigDecimal("15.00"), 2, new BigDecimal("30.00")));
        List<OrderService.CartLine> lines = List.of(line(PRODUCT_ID, 2), line(102L, 2));
        when(productCatalog.priceCart(MERCHANT_ID, lines)).thenReturn(cartOffer(items, "90.00", true));
        when(couponService.evaluate(USER_ID, COUPON_ID, MERCHANT_ID, new BigDecimal("90.00")))
                .thenReturn(selection(COUPON_ID, "20.00", true, null));

        OrderService.CartQuote quote = pricingService.quoteCart(USER_ID, MERCHANT_ID, lines, COUPON_ID);

        assertEquals(new OrderService.CartQuote(MERCHANT_ID, MERCHANT_NAME, items,
                new BigDecimal("90.00"), new BigDecimal("20.00"), new BigDecimal("70.00"),
                true, true, null, COUPON_ID), quote);
        verify(productCatalog).priceCart(MERCHANT_ID, lines);
        verify(couponService).evaluate(USER_ID, COUPON_ID, MERCHANT_ID, new BigDecimal("90.00"));
    }

    @Test
    @DisplayName("G-2 券不可用：购物车报价不抛错，按原价出价并带统一话术，不返回券 id")
    void quoteCartKeepsOriginalPriceWhenCouponUnavailable() {
        when(productCatalog.priceCart(eq(MERCHANT_ID), any()))
                .thenReturn(cartOffer(itemsOf(1, "30.00"), "30.00", true));
        when(couponService.evaluate(USER_ID, COUPON_ID, MERCHANT_ID, new BigDecimal("30.00")))
                .thenReturn(selection(null, "0.00", false, "优惠券不可用"));

        OrderService.CartQuote quote = pricingService.quoteCart(USER_ID, MERCHANT_ID,
                List.of(line(PRODUCT_ID, 1)), COUPON_ID);

        assertAll(
                () -> assertFalse(quote.couponApplied()),
                () -> assertEquals("优惠券不可用", quote.couponReason()),
                () -> assertNull(quote.userCouponId()),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(quote.discountAmount())),
                () -> assertEquals(new BigDecimal("30.00"), quote.payAmount()));
    }

    @Test
    @DisplayName("G-3 库存不足：catalog 的 inStock=false 原样透传，金额与券仍按整单算")
    void quoteCartPassesInsufficientStock() {
        when(productCatalog.priceCart(eq(MERCHANT_ID), any()))
                .thenReturn(cartOffer(itemsOf(3, "90.00"), "90.00", false));
        when(couponService.evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal("90.00")))
                .thenReturn(selection(null, "0.00", false, null));

        OrderService.CartQuote quote = pricingService.quoteCart(USER_ID, MERCHANT_ID,
                List.of(line(PRODUCT_ID, 3)), null);

        assertAll(
                () -> assertFalse(quote.inStock()),
                () -> assertEquals(new BigDecimal("90.00"), quote.originalAmount()),
                () -> assertEquals(new BigDecimal("90.00"), quote.payAmount()),
                () -> assertEquals(itemsOf(3, "90.00"), quote.items()));
    }

    @Test
    @DisplayName("G-4 商家暂停营业：catalog 的 BIZ_ERROR 原样上抛，券不参与判定")
    void quoteCartPropagatesMerchantError() {
        when(productCatalog.priceCart(eq(MERCHANT_ID), any()))
                .thenThrow(new BizException(ResultCode.BIZ_ERROR, "商家暂停营业"));

        assertBizError(ResultCode.BIZ_ERROR, "商家暂停营业",
                () -> pricingService.quoteCart(USER_ID, MERCHANT_ID, List.of(line(PRODUCT_ID, 1)), null));

        verifyNoInteractions(couponService);
    }

    @Test
    @DisplayName("G-5 空购物车：PARAM_ERROR「请选择商品」，商品与券都不查")
    void quoteCartRejectsEmptyLines() {
        assertBizError(ResultCode.PARAM_ERROR, "请选择商品",
                () -> pricingService.quoteCart(USER_ID, MERCHANT_ID, List.of(), null));

        verifyNoInteractions(productCatalog, couponService);
    }

    @Test
    @DisplayName("G-6 重复商品：报价前就拒绝，不打商品库也不判券")
    void quoteCartRejectsDuplicateLines() {
        assertBizError(ResultCode.PARAM_ERROR, "商品重复，请合并数量",
                () -> pricingService.quoteCart(USER_ID, MERCHANT_ID,
                        List.of(line(PRODUCT_ID, 1), line(PRODUCT_ID, 2)), null));

        verifyNoInteractions(productCatalog, couponService);
    }

    @Test
    @DisplayName("G-7 数量归一化在报价前：null 数量按 1 件交给商品库，券按快照原价判定")
    void quoteCartNormalizesLinesBeforeCatalog() {
        when(productCatalog.priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 1))))
                .thenReturn(cartOffer(itemsOf(1, "30.00"), "30.00", true));
        when(couponService.evaluate(USER_ID, null, MERCHANT_ID, new BigDecimal("30.00")))
                .thenReturn(selection(null, "0.00", false, null));

        OrderService.CartQuote quote = pricingService.quoteCart(USER_ID, MERCHANT_ID,
                List.of(line(PRODUCT_ID, null)), null);

        assertEquals(new BigDecimal("30.00"), quote.originalAmount());
        verify(productCatalog).priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 1)));
    }

    // ---------------------------------------------------------------- priceCart

    @Test
    @DisplayName("P-1 购物车定价：归一化后的行交给商品库，整单快照原样返回，本类不碰券")
    void priceCartForwardsNormalizedLines() {
        OrderProductCatalog.CartOffer offer = cartOffer(itemsOf(2, "60.00"), "60.00", true);
        when(productCatalog.priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 2)))).thenReturn(offer);

        OrderProductCatalog.CartOffer result =
                pricingService.priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 2)));

        assertSame(offer, result, "整单快照由 catalog 生成，本类不得再算一遍");
        verify(productCatalog).priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 2)));
        verifyNoInteractions(couponService);
    }

    @Test
    @DisplayName("P-2 null 数量先补 1 再查商品：商品库只看到合法数量")
    void priceCartNormalizesQuantity() {
        when(productCatalog.priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 1))))
                .thenReturn(cartOffer(itemsOf(1, "30.00"), "30.00", true));

        pricingService.priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, null)));

        verify(productCatalog).priceCart(MERCHANT_ID, List.of(line(PRODUCT_ID, 1)));
    }

    @Test
    @DisplayName("P-3 行数上限是闭区间：正好 20 行放行并整单下传")
    void priceCartAcceptsMaxLines() {
        List<OrderService.CartLine> lines = cartLines(MAX_CART_LINES);
        when(productCatalog.priceCart(eq(MERCHANT_ID), any()))
                .thenReturn(cartOffer(itemsOf(1, "30.00"), "30.00", true));

        pricingService.priceCart(MERCHANT_ID, lines);

        verify(productCatalog).priceCart(MERCHANT_ID, lines);
    }

    @Test
    @DisplayName("P-4 21 行超限：PARAM_ERROR，商品库不查")
    void priceCartRejectsTooManyLines() {
        assertBizError(ResultCode.PARAM_ERROR, "一次最多结算 " + MAX_CART_LINES + " 件商品",
                () -> pricingService.priceCart(MERCHANT_ID, cartLines(MAX_CART_LINES + 1)));

        verifyNoInteractions(productCatalog);
    }

    @Test
    @DisplayName("P-5 商家校验归商品库：merchantId 为 null 也原样下传，异常由 catalog 抛")
    void priceCartForwardsMerchantIdWithoutValidating() {
        when(productCatalog.priceCart(null, List.of(line(PRODUCT_ID, 1))))
                .thenThrow(new BizException(ResultCode.PARAM_ERROR, "缺少商家"));

        assertBizError(ResultCode.PARAM_ERROR, "缺少商家",
                () -> pricingService.priceCart(null, List.of(line(PRODUCT_ID, 1))));

        verify(productCatalog).priceCart(null, List.of(line(PRODUCT_ID, 1)));
    }

    // ------------------------------------------------------------------ helpers

    private static OrderProductCatalog.ProductOffer offer(int stock, boolean merchantFound) {
        return new OrderProductCatalog.ProductOffer(PRODUCT_ID, PRODUCT_TITLE, MERCHANT_ID, MERCHANT_NAME,
                SALE_PRICE, stock, merchantFound);
    }

    private static OrderProductCatalog.ProductOffer offerWithPrice(String salePrice, int stock) {
        return new OrderProductCatalog.ProductOffer(PRODUCT_ID, PRODUCT_TITLE, MERCHANT_ID, MERCHANT_NAME,
                new BigDecimal(salePrice), stock, true);
    }

    private static OrderProductCatalog.CartOffer cartOffer(List<OrderItem> items, String originalAmount,
                                                           boolean inStock) {
        return new OrderProductCatalog.CartOffer(MERCHANT_ID, MERCHANT_NAME, items,
                new BigDecimal(originalAmount), inStock);
    }

    private static OrderCouponService.CouponSelection selection(Long couponId, String discount, boolean applied,
                                                                String reason) {
        return new OrderCouponService.CouponSelection(couponId, new BigDecimal(discount), applied, reason);
    }

    private static List<OrderItem> itemsOf(int quantity, String amount) {
        return List.of(new OrderItem(PRODUCT_ID, PRODUCT_TITLE, SALE_PRICE, quantity, new BigDecimal(amount)));
    }

    private static List<OrderService.CartLine> cartLines(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(index -> line((long) index, 1))
                .toList();
    }

    private static OrderService.CartLine line(Long productId, Integer quantity) {
        return new OrderService.CartLine(productId, quantity);
    }

    private static OrderService.AmountSnapshot snapshot(String original, String discount, String pay) {
        return new OrderService.AmountSnapshot(decimalOrNull(original), decimalOrNull(discount),
                decimalOrNull(pay));
    }

    private static BigDecimal decimalOrNull(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static String quantityMessage(int maxQuantity) {
        return "购买数量需在 1–" + maxQuantity + " 之间";
    }

    private static void assertQuantityError(Executable action, int maxQuantity) {
        assertBizError(ResultCode.PARAM_ERROR, quantityMessage(maxQuantity), action);
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }
}
