package com.locallife.product.controller;

import com.locallife.common.api.R;
import com.locallife.product.entity.Product;
import com.locallife.product.service.ProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    @GetMapping
    public R<List<Product>> list(@RequestParam(required = false) Long merchantId,
                                 @RequestParam(required = false) String keyword) {
        return R.ok(productService.list(merchantId, keyword));
    }

    @GetMapping("/{id}")
    public R<Product> detail(@PathVariable Long id) {
        return R.ok(productService.detail(id));
    }
}