package com.locallife.order.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    public record CreateReq(Long productId, Integer quantity, Long userCouponId) {}

    @GetMapping("/mine")
    public R<List<Order>> mine(@RequestParam(required = false) Integer status) {
        return R.ok(orderService.myOrders(UserContext.userId(), status));
    }

    @GetMapping("/{orderNo}")
    public R<Order> detail(@PathVariable String orderNo) {
        return R.ok(orderService.detail(UserContext.userId(), orderNo));
    }

    @PostMapping
    public R<Order> create(@RequestBody CreateReq req) {
        return R.ok(orderService.create(UserContext.userId(), req.productId(),
                req.quantity() == null ? 1 : req.quantity(), req.userCouponId()));
    }

    @PostMapping("/{orderNo}/cancel")
    public R<Void> cancel(@PathVariable String orderNo) {
        orderService.cancel(UserContext.userId(), orderNo);
        return R.ok();
    }
}