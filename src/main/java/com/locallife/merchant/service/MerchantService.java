package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MerchantService {

    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;

    /**
     * 商家列表。keyword 同时匹配店名 / 品类 / 地址 / 标签——
     * 页面上的占位符写的是「搜店名、品类、街区」，服务端只搜店名就是骗人。
     * <p>
     * 价格、评分、包间、地铁距离同样写进 WHERE，先过滤再 {@code selectPage}；
     * 不能先取前 N 条再由调用方过滤，否则「符合条件的商家」会被分页截断。
     */
    public PageResult<Merchant> list(String category, String keyword,
                                     BigDecimal maxAvgPrice, BigDecimal minRating,
                                     Boolean hasPrivateRoom, Integer maxMetroDistanceM,
                                     PageQuery query) {
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;
        LambdaQueryWrapper<Merchant> w = new LambdaQueryWrapper<Merchant>()
                // 平台账号正常只代表能登录；C 端只展示真正开门营业的店
                .eq(Merchant::getStatus, 1)
                .eq(Merchant::getOpenStatus, 1)
                .eq(StringUtils.hasText(category), Merchant::getCategory, category)
                .le(maxAvgPrice != null, Merchant::getAvgPrice, maxAvgPrice)
                .ge(minRating != null, Merchant::getRating, minRating)
                .eq(hasPrivateRoom != null, Merchant::getHasPrivateRoom,
                        Boolean.TRUE.equals(hasPrivateRoom) ? 1 : 0)
                .le(maxMetroDistanceM != null, Merchant::getMetroDistanceM, maxMetroDistanceM);
        if (kw != null) {
            w.and(x -> x.like(Merchant::getName, kw)
                    .or().like(Merchant::getCategory, kw)
                    .or().like(Merchant::getAddress, kw)
                    .or().like(Merchant::getTags, kw));
        }
        // id 是 tie-breaker：同评分的商家不能靠数据库默认顺序，否则翻页会重复/漏
        w.orderByDesc(Merchant::getRating).orderByDesc(Merchant::getId);
        return PageResult.of(merchantMapper.selectPage(query.toPage(), w));
    }

    /** 分类下拉：从全库取。分页后当前页可能只含一两个品类，不能在页面上算 */
    public List<String> categories() {
        return merchantMapper.selectCategories();
    }

    public Merchant detail(Long id) {
        Merchant m = merchantMapper.selectById(id);
        // 停用、待开业、停业对 C 端都是「不存在」，不暴露商家的账号状态
        if (m == null || m.getStatus() == null || m.getStatus() != 1
                || m.getOpenStatus() == null || m.getOpenStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "merchant not found");
        }
        return m;
    }

    public PageResult<Product> products(Long merchantId, PageQuery query) {
        // 商家详情不可见时，店内套餐也不该能被单独翻出来；统一走 detail 的 NOT_FOUND
        detail(merchantId);
        return PageResult.of(productMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Product>()
                        .eq(Product::getMerchantId, merchantId)
                        .eq(Product::getStatus, 1)
                        .orderByAsc(Product::getSalePrice)
                        .orderByAsc(Product::getId)));
    }
}