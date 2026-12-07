package com.locallife.product.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductMapper productMapper;
    private final MerchantDirectory merchantDirectory;

    /**
     * 套餐列表。排序必须在数据库里做：分页之后前端再排只是「把当前页重排一遍」，第二页会接错。
     * <p>
     * sort 只认三个值，其它一律按默认（价格升序）处理——参数写错就回落到可用排序，
     * 比抛 400 让调用方猜更省事。
     * <p>
     * maxPrice / inStockOnly 是 6B 给 Agent 加的服务端筛选：它与排序、分页一起下推到 SQL，
     * 不能先取前 N 条再由 Python 过滤。
     */
    public PageResult<Product> list(ProductListQuery query, PageQuery page) {
        String kw = StringUtils.hasText(query.keyword()) ? query.keyword().trim() : null;
        LambdaQueryWrapper<Product> w = new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                // C 端只看到营业中商家的商品；待开业/停业/被停用店铺的菜即使上架也不展示。
                // 商家营业状态这里仍用同库子查询（分页必须下推 SQL）；实体级判断走 MerchantLookup，
                // 避免 product 反向依赖 merchant 模块。
                .inSql(Product::getMerchantId,
                        "SELECT id FROM merchant WHERE status = 1 AND open_status = 1")
                .eq(query.merchantId() != null, Product::getMerchantId, query.merchantId())
                .like(kw != null, Product::getTitle, kw)
                .le(query.maxPrice() != null, Product::getSalePrice, query.maxPrice())
                .gt(Boolean.TRUE.equals(query.inStockOnly()), Product::getStock, 0);
        applySort(w, query.sort());
        return PageResult.of(productMapper.selectPage(page.toPage(), w));
    }

    /** 降序规则：price-desc 按售价、stock 按库存；null 与写错的值统一回落到价格升序。 */
    private void applySort(LambdaQueryWrapper<Product> w, String sort) {
        switch (sort == null ? "" : sort) {
            case "price-desc" -> w.orderByDesc(Product::getSalePrice).orderByDesc(Product::getId);
            case "stock" -> w.orderByDesc(Product::getStock).orderByDesc(Product::getId);
            default -> w.orderByAsc(Product::getSalePrice).orderByAsc(Product::getId);
        }
    }

    public Product detail(Long id) {
        Product p = productMapper.selectById(id);
        if (!isOnSaleProduct(p)) {
            throw new BizException(ResultCode.NOT_FOUND, "product not found");
        }
        // 商品本身在售还不够：商家停用/待开业/停业时，商品详情同样不可见
        MerchantDirectory.MerchantSnapshot merchant = merchantDirectory.find(p.getMerchantId());
        if (!isOperating(merchant)) {
            throw new BizException(ResultCode.NOT_FOUND, "product not found");
        }
        return p;
    }

    /** 商品必须存在且已上架；status 缺失按未上架处理。 */
    private static boolean isOnSaleProduct(Product product) {
        return product != null
                && product.getStatus() != null
                && product.getStatus() == 1;
    }

    /** 商家必须存在、账号正常且营业中；任一状态缺失都按不可见处理。 */
    private static boolean isOperating(MerchantDirectory.MerchantSnapshot merchant) {
        return merchant != null
                && merchant.status() != null
                && merchant.status() == 1
                && merchant.openStatus() != null
                && merchant.openStatus() == 1;
    }
}
