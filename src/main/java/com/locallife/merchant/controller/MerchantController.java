package com.locallife.merchant.controller;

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
    public R<List<Merchant>> list(@RequestParam(required = false) String category,
                                  @RequestParam(required = false) String keyword) {
        return R.ok(merchantService.list(category, keyword));
    }

    @GetMapping("/{id}")
    public R<Merchant> detail(@PathVariable Long id) {
        return R.ok(merchantService.detail(id));
    }

    @GetMapping("/{id}/products")
    public R<List<Product>> products(@PathVariable Long id) {
        return R.ok(merchantService.products(id));
    }
}