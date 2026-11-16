package com.locallife.order.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderCreateService;
import com.locallife.order.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final OrderCreateService orderCreateService;

    /**
     * quantity 只做非空兜底，上限由 Service 读配置（order.max-quantity）判断，
     * 免同一个约束在两个地方各写一遍还不一致。
     * requestId 是幂等键：前端每次进结算页生成一个，重复提交拿回同一张单。
     */
    public record CreateReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity,
            Long userCouponId,
            @Size(max = 64, message = "幂等键过长") String requestId) {}

    @GetMapping("/mine")
    public R<List<Order>> mine(@RequestParam(required = false) Integer status) {
        return R.ok(orderService.myOrders(UserContext.userId(), status));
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
        return R.ok(orderCreateService.create(UserContext.userId(), req.productId(),
                req.quantity(), req.userCouponId(), req.requestId()));
    }

    @PostMapping("/{orderNo}/cancel")
    public R<Void> cancel(@PathVariable String orderNo) {
        orderService.cancel(UserContext.userId(), orderNo);
        return R.ok();
    }
}
