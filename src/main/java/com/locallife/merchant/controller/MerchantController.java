package com.locallife.merchant.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.service.MerchantService;
import com.locallife.product.entity.Product;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/merchants")
@RequiredArgsConstructor
public class MerchantController {

    private final MerchantService merchantService;

    @GetMapping
    public R<PageResult<Merchant>> list(@RequestParam(required = false) String category,
                                        @RequestParam(required = false) String keyword,
                                        PageQuery page) {
        return R.ok(merchantService.list(category, keyword, page));
    }

    /** 分类 chip 的数据源。必须走全库，不能从当前页摘 */
    @GetMapping("/categories")
    public R<List<String>> categories() {
        return R.ok(merchantService.categories());
    }

    @GetMapping("/{id}")
    public R<Merchant> detail(@PathVariable Long id) {
        return R.ok(merchantService.detail(id));
    }

    @GetMapping("/{id}/products")
    public R<PageResult<Product>> products(@PathVariable Long id, PageQuery page) {
        return R.ok(merchantService.products(id, page));
    }
}