package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
@RequiredArgsConstructor
public class MerchantService {

    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;

    public List<Merchant> list(String category, String keyword) {
        return merchantMapper.selectList(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getStatus, 1)
                .eq(StringUtils.hasText(category), Merchant::getCategory, category)
                .like(StringUtils.hasText(keyword), Merchant::getName, keyword)
                .orderByDesc(Merchant::getRating));
    }

    public Merchant detail(Long id) {
        Merchant m = merchantMapper.selectById(id);
        if (m == null || m.getStatus() == null || m.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "merchant not found");
        }
        return m;
    }

    public List<Product> products(Long merchantId) {
        return productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .eq(Product::getStatus, 1)
                .orderByAsc(Product::getSalePrice));
    }
}