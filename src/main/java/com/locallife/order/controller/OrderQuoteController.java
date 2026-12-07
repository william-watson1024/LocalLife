package com.locallife.order.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.order.controller.OrderRequests.CartQuoteReq;
import com.locallife.order.controller.OrderRequests.QuoteReq;
import com.locallife.order.service.OrderPricingService;
import com.locallife.order.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 只读报价：单菜品报价与购物车报价。
 * <p>
 * 不扣库存、不锁券、不走下单防刷；路径与返回结构保持 {@code /api/orders} 原有契约。
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderQuoteController {

    private final OrderPricingService orderPricingService;

    @PostMapping("/quote")
    public R<OrderService.Quote> quote(@RequestBody @Valid QuoteReq req) {
        return R.ok(orderPricingService.quote(UserContext.userId(), req.productId(),
                req.quantity(), req.userCouponId()));
    }

    /** 购物车报价：一次一组同商家商品，返回明细、总额与券是否可用。 */
    @PostMapping("/cart/quote")
    public R<OrderService.CartQuote> cartQuote(@RequestBody @Valid CartQuoteReq req) {
        return R.ok(orderPricingService.quoteCart(UserContext.userId(), req.merchantId(),
                toCartLines(req.items()), req.userCouponId()));
    }

    private static List<OrderService.CartLine> toCartLines(
            List<OrderRequests.CartLineReq> items) {
        return items == null ? List.of()
                : items.stream()
                        .map(i -> new OrderService.CartLine(i.productId(), i.quantity()))
                        .toList();
    }
}
