package com.locallife.product.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.product.entity.Product;
import com.locallife.product.service.ProductListQuery;
import com.locallife.product.service.ProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    /**
     * 筛选条件按名字绑定到 {@link ProductListQuery}：参数不传即为 {@code null}，不填默认值。
     * <p>
     * sort：price-asc（默认）/ price-desc / stock。
     * maxPrice 是套餐单价上限，inStockOnly=true 只保留 stock &gt; 0；两者都在分页前过滤。
     */
    @GetMapping
    public R<PageResult<Product>> list(ProductListQuery query, PageQuery page) {
        return R.ok(productService.list(query, page));
    }

    @GetMapping("/{id}")
    public R<Product> detail(@PathVariable Long id) {
        return R.ok(productService.detail(id));
    }
}
