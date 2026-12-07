package com.locallife.order.controller;

import com.locallife.auth.CustomerGuard;
import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.order.controller.OrderRequests.CartCreateReq;
import com.locallife.order.controller.OrderRequests.CreateReq;
import com.locallife.order.entity.Order;
import com.locallife.order.service.CartCreateCommand;
import com.locallife.order.service.OrderCreateCommand;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 下单写入口：单菜品下单与购物车下单。
 * <p>
 * 幂等键、用户锁、待支付上限、金额快照校验都由 {@link OrderCreateService} 统一处理，
 * 路径与返回结构保持 {@code /api/orders} 原有契约。
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderCreateController {

    private final OrderCreateService orderCreateService;
    private final CustomerGuard customerGuard;

    /** 购物车下单：同一商家多道菜生成一张多 item 订单。 */
    @PostMapping("/cart")
    public R<Order> createCart(@RequestBody @Valid CartCreateReq req) {
        customerGuard.requireNotAdmin();
        OrderService.AmountSnapshot expected = new OrderService.AmountSnapshot(
                req.expectedOriginalAmount(), req.expectedDiscountAmount(),
                req.expectedPayAmount());
        return R.ok(orderCreateService.createCart(new CartCreateCommand(UserContext.userId(),
                req.merchantId(), toCartLines(req.items()), req.userCouponId(), req.requestId(),
                expected)));
    }

    @PostMapping
    public R<Order> create(@RequestBody @Valid CreateReq req) {
        customerGuard.requireNotAdmin();
        OrderService.AmountSnapshot expected = new OrderService.AmountSnapshot(
                req.expectedOriginalAmount(), req.expectedDiscountAmount(),
                req.expectedPayAmount());
        return R.ok(orderCreateService.create(new OrderCreateCommand(UserContext.userId(),
                req.productId(), req.quantity(), req.userCouponId(), req.requestId(), expected)));
    }

    private static List<OrderService.CartLine> toCartLines(
            List<OrderRequests.CartLineReq> items) {
        return items == null ? List.of()
                : items.stream()
                        .map(i -> new OrderService.CartLine(i.productId(), i.quantity()))
                        .toList();
    }
}
