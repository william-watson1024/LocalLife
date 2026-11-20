package com.locallife.product.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductMapper productMapper;

    /**
     * 套餐列表。排序必须在数据库里做：分页之后前端再排只是「把当前页重排一遍」，第二页会接错。
     * <p>
     * sort 只认三个值，其它一律按默认（价格升序）处理——参数写错就回落到可用排序，
     * 比抛 400 让调用方猜更省事。
     * <p>
     * maxPrice / inStockOnly 是 6B 给 Agent 加的服务端筛选：它与排序、分页一起下推到 SQL，
     * 不能先取前 N 条再由 Python 过滤。
     */
    public PageResult<Product> list(Long merchantId, String keyword, BigDecimal maxPrice,
                                    Boolean inStockOnly, String sort, PageQuery query) {
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;
        LambdaQueryWrapper<Product> w = new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .eq(merchantId != null, Product::getMerchantId, merchantId)
                .like(kw != null, Product::getTitle, kw)
                .le(maxPrice != null, Product::getSalePrice, maxPrice)
                .gt(Boolean.TRUE.equals(inStockOnly), Product::getStock, 0);
        switch (sort == null ? "" : sort) {
            case "price-desc" -> w.orderByDesc(Product::getSalePrice).orderByDesc(Product::getId);
            case "stock" -> w.orderByDesc(Product::getStock).orderByDesc(Product::getId);
            default -> w.orderByAsc(Product::getSalePrice).orderByAsc(Product::getId);
        }
        return PageResult.of(productMapper.selectPage(query.toPage(), w));
    }

    public Product detail(Long id) {
        Product p = productMapper.selectById(id);
        if (p == null || p.getStatus() == null || p.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "product not found");
        }
        return p;
    }
}