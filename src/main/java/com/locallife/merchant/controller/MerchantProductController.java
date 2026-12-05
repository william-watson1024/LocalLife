package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.product.entity.Product;
import com.locallife.product.service.MerchantProductService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 商户菜品管理。身份由 {@code MerchantAuthInterceptor} 注入；merchantId 永远从 token 取，
 * 不接受请求体传入，避免 A 店改到 B 店的菜。
 * <p>
 * 不提供 DELETE：订单引用 product.id，下架（status=0）代替删除。
 */
@RestController
@RequestMapping("/api/merchant/products")
@RequiredArgsConstructor
public class MerchantProductController {

    private final MerchantProductService productService;

    @GetMapping
    public R<PageResult<Product>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        return R.ok(productService.list(MerchantContext.merchantId(), status, keyword, page));
    }

    @PostMapping
    public R<Product> create(
            @RequestBody @Valid MerchantProductService.CreateProductRequest req) {
        return R.ok(productService.create(MerchantContext.merchantId(), req));
    }

    @PutMapping("/{id}")
    public R<Product> update(
            @PathVariable Long id,
            @RequestBody @Valid MerchantProductService.UpdateProductRequest req) {
        return R.ok(productService.update(MerchantContext.merchantId(), id, req));
    }

    @PatchMapping("/{id}/status")
    public R<Product> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid MerchantProductService.UpdateStatusRequest req) {
        return R.ok(productService.updateStatus(MerchantContext.merchantId(), id, req.status()));
    }
}
