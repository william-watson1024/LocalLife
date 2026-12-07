package com.locallife.cart.controller;

import com.locallife.auth.CustomerGuard;
import com.locallife.auth.UserContext;
import com.locallife.cart.service.CartReadService;
import com.locallife.cart.service.CartService;
import com.locallife.cart.service.CartView;
import com.locallife.common.api.R;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端购物车接口。全部走用户登录：user_id 只从 {@link UserContext} 取，
 * 不接受 query/body 传 userId，拿不到别人的 id 就动不了别人的购物车。
 * <p>
 * {@code /api/cart/**} 落在 AuthInterceptor 的 {@code /api/**} 范围内，未登录在进 Controller 前 401。
 * 读（列表）走 {@link CartReadService}，写（加购/改数量/删除/清空）走 {@link CartService}。
 */
@RestController
@RequestMapping("/api/cart")
@RequiredArgsConstructor
public class CartController {

    private final CartReadService cartReadService;
    private final CartService cartService;
    private final CustomerGuard customerGuard;

    public record AddReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity) {}

    public record UpdateReq(
            @NotNull(message = "缺少数量") Integer quantity) {}

    /** 购物车列表：按商家分组，商品被删/下架仍返回行并带 status。 */
    @GetMapping
    public R<CartView> list() {
        return R.ok(cartReadService.list(UserContext.userId()));
    }

    /** 角标总数。 */
    @GetMapping("/count")
    public R<CartService.CountView> count() {
        return R.ok(cartService.count(UserContext.userId()));
    }

    /** 加购：quantity 默认 1，同商品累加；返回总件数与最终行。 */
    @PostMapping("/items")
    public R<CartService.AddResult> add(@RequestBody @Valid AddReq req) {
        customerGuard.requireNotAdmin();
        return R.ok(cartService.add(UserContext.userId(), req.productId(), req.quantity()));
    }

    /** 改数量：1..上限；0 删除。 */
    @PutMapping("/items/{productId}")
    public R<CartService.CountView> update(@PathVariable Long productId,
                                           @RequestBody @Valid UpdateReq req) {
        customerGuard.requireNotAdmin();
        return R.ok(cartService.updateQuantity(UserContext.userId(), productId, req.quantity()));
    }

    /** 删除一个商品（幂等）。 */
    @DeleteMapping("/items/{productId}")
    public R<Void> remove(@PathVariable Long productId) {
        customerGuard.requireNotAdmin();
        cartService.remove(UserContext.userId(), productId);
        return R.ok();
    }

    /** 清空：传 merchantId 只清该商家；不传清空全部（前端下单后请按商家清）。 */
    @DeleteMapping
    public R<Void> clear(@RequestParam(required = false) Long merchantId) {
        customerGuard.requireNotAdmin();
        cartService.clear(UserContext.userId(), merchantId);
        return R.ok();
    }
}
