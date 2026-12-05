package com.locallife.order.controller;

import com.locallife.auth.CustomerGuard;
import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.order.aftersale.AfterSaleService;
import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService;
import com.locallife.payment.service.UserRefundService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final OrderCreateService orderCreateService;
    private final UserRefundService userRefundService;
    private final AfterSaleService afterSaleService;
    private final CustomerGuard customerGuard;

    /**
     * quantity 只做非空兜底，上限由 Service 读配置（order.max-quantity）判断，
     * 免同一个约束在两个地方各写一遍还不一致。
     * requestId 是幂等键：前端每次进结算页生成一个，重复提交拿回同一张单。
     * expected* 是用户确认时看到的金额：Agent 传入后，Java 在扣库存的同一次事务里
     * 校验当前计算出的金额，避免报价与落库之间改价导致按未确认金额建单。
     */
    public record CreateReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity,
            Long userCouponId,
            @Size(max = 64, message = "幂等键过长") String requestId,
            BigDecimal expectedOriginalAmount,
            BigDecimal expectedDiscountAmount,
            BigDecimal expectedPayAmount) {}

    /**
     * 只读报价。字段统一用 userCouponId，和 create 的券参数同名，
     * 避免 Agent 把券模板 id（templateId）误传进来。
     */
    public record QuoteReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity,
            Long userCouponId) {}

    /** 购物车结算的一行；数量上限由 Service 读 order.max-quantity 判断。 */
    public record CartLineReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity) {}

    /**
     * 购物车报价。merchantId 必填，items 必须同属该商家；
     * 跨商家要由前端按商家分组后分别调用，一次请求只报一张单。
     */
    public record CartQuoteReq(
            @NotNull(message = "缺少商家") Long merchantId,
            @NotEmpty(message = "请选择商品")
            @Size(max = OrderService.MAX_CART_LINES,
                    message = "一次最多结算 " + OrderService.MAX_CART_LINES + " 件商品")
            List<@Valid CartLineReq> items,
            Long userCouponId) {}

    /** 购物车下单：结构与单菜品下单一致，多一个 merchantId 和 items 数组。 */
    public record CartCreateReq(
            @NotNull(message = "缺少商家") Long merchantId,
            @NotEmpty(message = "请选择商品")
            @Size(max = OrderService.MAX_CART_LINES,
                    message = "一次最多结算 " + OrderService.MAX_CART_LINES + " 件商品")
            List<@Valid CartLineReq> items,
            Long userCouponId,
            @Size(max = 64, message = "幂等键过长") String requestId,
            BigDecimal expectedOriginalAmount,
            BigDecimal expectedDiscountAmount,
            BigDecimal expectedPayAmount) {}

    /**
     * 退款申请的可选 body。旧客户端/Agent 不传 body 时 req 为 null，
     * UserRefundService 会落到默认原因「其他」，行为与改造前一致。
     */
    public record RefundReq(
            @Pattern(regexp = "NOT_WANT|PLAN_CHANGED|WRONG_PURCHASE|OTHER",
                    message = "退款原因不正确") String reasonCode,
            @Size(max = 200, message = "退款说明不能超过 200 字") String reasonText) {}

    @GetMapping("/mine")
    public R<PageResult<Order>> mine(@RequestParam(required = false) Integer status, PageQuery page) {
        return R.ok(orderService.myOrders(UserContext.userId(), status, page));
    }

    /** Agent 查历史购买记录：先筛选再分页，结果不包含券码。 */
    @GetMapping("/mine/search")
    public R<PageResult<OrderService.OrderSearchItem>> searchMine(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String merchantName,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            LocalDateTime paidFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            LocalDateTime paidTo,
            @RequestParam(defaultValue = "created") String sort,
            PageQuery page) {
        return R.ok(orderService.searchMyOrders(UserContext.userId(), status, keyword,
                merchantName, paidFrom, paidTo, sort, page));
    }

    @PostMapping("/quote")
    public R<OrderService.Quote> quote(@RequestBody @Valid QuoteReq req) {
        return R.ok(orderService.quote(UserContext.userId(), req.productId(),
                req.quantity(), req.userCouponId()));
    }

    /** 购物车报价：一次一组同商家商品，返回明细、总额与券是否可用。 */
    @PostMapping("/cart/quote")
    public R<OrderService.CartQuote> cartQuote(@RequestBody @Valid CartQuoteReq req) {
        return R.ok(orderService.quoteCart(UserContext.userId(), req.merchantId(),
                toCartLines(req.items()), req.userCouponId()));
    }

    /**
     * 购物车下单：同一商家多道菜生成一张多 item 订单。
     * 幂等键、用户锁、待支付上限、金额快照校验与单菜品下单共用同一套实现。
     */
    @PostMapping("/cart")
    public R<Order> createCart(@RequestBody @Valid CartCreateReq req) {
        customerGuard.requireNotAdmin();
        OrderService.AmountSnapshot expected = new OrderService.AmountSnapshot(
                req.expectedOriginalAmount(), req.expectedDiscountAmount(),
                req.expectedPayAmount());
        return R.ok(orderCreateService.createCart(UserContext.userId(), req.merchantId(),
                toCartLines(req.items()), req.userCouponId(), req.requestId(), expected));
    }

    /**
     * 按幂等键找回订单。建单请求超时但可能已落库时，Agent 用它判断要不要把
     * 待确认动作标成已执行；只返回 orderNo/金额等白名单字段，不返回券码。
     */
    @GetMapping("/by-request/{requestId}")
    public R<OrderCreateService.OrderRef> byRequest(@PathVariable String requestId) {
        return R.ok(orderCreateService.findByRequest(UserContext.userId(), requestId));
    }

    @GetMapping("/{orderNo}")
    public R<Order> detail(@PathVariable String orderNo) {
        return R.ok(orderService.detail(UserContext.userId(), orderNo));
    }

    @GetMapping("/{orderNo}/voucher")
    public R<OrderService.Voucher> voucher(@PathVariable String orderNo) {
        return R.ok(orderService.voucher(UserContext.userId(), orderNo));
    }

    @PostMapping
    public R<Order> create(@RequestBody @Valid CreateReq req) {
        customerGuard.requireNotAdmin();
        OrderService.AmountSnapshot expected = new OrderService.AmountSnapshot(
                req.expectedOriginalAmount(), req.expectedDiscountAmount(),
                req.expectedPayAmount());
        return R.ok(orderCreateService.create(UserContext.userId(), req.productId(),
                req.quantity(), req.userCouponId(), req.requestId(), expected));
    }

    @PostMapping("/{orderNo}/cancel")
    public R<Void> cancel(@PathVariable String orderNo) {
        orderService.cancel(UserContext.userId(), orderNo);
        return R.ok();
    }

    /**
     * 用户申请退款：只有已支付、未核销的订单能进入；重复申请幂等返回已有退款单。
     * <p>
     * body 可选：不传 / 空 body 走旧行为（原因默认「其他」）；传了则限制四个原因枚举，
     * 补充说明最多 200 字。退款状态仍以 payment_refund 为准，原因只做记录。
     */
    @PostMapping("/{orderNo}/refund")
    public R<UserRefundService.RefundState> refund(
            @PathVariable String orderNo,
            @RequestBody(required = false) @Valid RefundReq req) {
        String reasonCode = req == null ? null : req.reasonCode();
        String reasonText = req == null ? null : req.reasonText();
        return R.ok(userRefundService.apply(
                UserContext.userId(), orderNo, reasonCode, reasonText));
    }

    /**
     * 用户售后进度：订单归属校验后返回最新用户退款单、用户填写的原因和时间线。
     * 不存在或不是本人的订单统一 404，不区分「单号不存在」与「不是你的单」。
     */
    @GetMapping("/{orderNo}/after-sale")
    public R<AfterSaleService.AfterSaleView> afterSale(@PathVariable String orderNo) {
        return R.ok(afterSaleService.afterSale(UserContext.userId(), orderNo));
    }

    private static List<OrderService.CartLine> toCartLines(List<CartLineReq> items) {
        return items == null ? List.of()
                : items.stream().map(i -> new OrderService.CartLine(i.productId(), i.quantity())).toList();
    }
}
