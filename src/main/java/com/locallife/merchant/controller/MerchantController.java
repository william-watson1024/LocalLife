package com.locallife.merchant.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.service.MerchantListQuery;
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

    /**
     * 筛选条件全部下推到 SQL，在分页之前生效。
     * keyword 是地址/店名/标签/品类的文本匹配（例如「国贸」匹配 address），不是距离检索。
     * <p>
     * 筛选条件按名字绑定到 {@link MerchantListQuery}：参数不传即为 {@code null}，
     * 传入非法数字时和原来一样走全局异常兜底，不做额外的默认值填充。
     */
    @GetMapping
    public R<PageResult<Merchant>> list(MerchantListQuery query, PageQuery page) {
        return R.ok(merchantService.list(query, page));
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
