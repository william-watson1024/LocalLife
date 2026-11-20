package com.locallife.product.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.product.entity.Product;
import com.locallife.product.service.ProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    /**
     * sort：price-asc（默认）/ price-desc / stock。
     * maxPrice 是套餐单价上限，inStockOnly=true 只保留 stock &gt; 0；两者都在分页前过滤。
     */
    @GetMapping
    public R<PageResult<Product>> list(@RequestParam(required = false) Long merchantId,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) BigDecimal maxPrice,
                                       @RequestParam(required = false) Boolean inStockOnly,
                                       @RequestParam(required = false) String sort,
                                       PageQuery page) {
        return R.ok(productService.list(merchantId, keyword, maxPrice, inStockOnly, sort, page));
    }

    @GetMapping("/{id}")
    public R<Product> detail(@PathVariable Long id) {
        return R.ok(productService.detail(id));
    }
}