package com.locallife.product.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

/**
 * 商家侧菜品管理：只能看/改自己店的菜。
 * <p>
 * 不做物理删除：订单里引用了 product.id，删掉会让历史订单关联不到菜品；
 * 「删除」统一走下架（status=0），C 端 {@link ProductService} 只查 status=1，下架即对顾客不可见。
 * <p>
 * merchantId 一律由 Controller 从商户 token 取，请求体里没有这个字段；
 * 所有写操作都用 id + merchant_id 做条件更新，避免拿 id 改到别家的菜。
 */
@Service
@RequiredArgsConstructor
public class MerchantProductService {

    private final ProductMapper productMapper;

    public record CreateProductRequest(
            @NotBlank(message = "请输入菜名")
            @Size(max = 64, message = "菜名最多 64 个字符") String title,
            @Size(max = 255, message = "描述最多 255 个字符") String description,
            @NotNull(message = "请输入原价")
            @DecimalMin(value = "0.01", message = "原价必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "原价最多两位小数") BigDecimal originalPrice,
            @NotNull(message = "请输入售价")
            @DecimalMin(value = "0.01", message = "售价必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "售价最多两位小数") BigDecimal salePrice,
            @NotNull(message = "请输入库存")
            @Min(value = 0, message = "库存不能小于 0")
            @Max(value = 999999, message = "库存不能超过 999999") Integer stock,
            @Min(value = 0, message = "状态不正确")
            @Max(value = 1, message = "状态不正确") Integer status) {}

    public record UpdateProductRequest(
            @NotBlank(message = "请输入菜名")
            @Size(max = 64, message = "菜名最多 64 个字符") String title,
            @Size(max = 255, message = "描述最多 255 个字符") String description,
            @NotNull(message = "请输入原价")
            @DecimalMin(value = "0.01", message = "原价必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "原价最多两位小数") BigDecimal originalPrice,
            @NotNull(message = "请输入售价")
            @DecimalMin(value = "0.01", message = "售价必须大于 0")
            @Digits(integer = 8, fraction = 2, message = "售价最多两位小数") BigDecimal salePrice,
            @NotNull(message = "请输入库存")
            @Min(value = 0, message = "库存不能小于 0")
            @Max(value = 999999, message = "库存不能超过 999999") Integer stock) {}

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "状态不正确")
            @Max(value = 1, message = "状态不正确") Integer status) {}

    /**
     * 本店菜品列表，含已下架。status 为空表示全部。
     * <p>
     * 排序下推到 SQL：created_at 让新菜在前，id 是唯一键，作为同秒创建时的 tie-breaker，
     * 两列都不随业务变化，翻页时不会出现「第 2 页重复/漏掉第 1 页的菜」。
     */
    public PageResult<Product> list(Long merchantId, Integer status, String keyword, PageQuery query) {
        if (status != null && (status < 0 || status > 1)) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;
        LambdaQueryWrapper<Product> w = new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .eq(status != null, Product::getStatus, status)
                .like(kw != null, Product::getTitle, kw)
                .orderByDesc(Product::getCreatedAt)
                .orderByDesc(Product::getId);
        return PageResult.of(productMapper.selectPage(query.toPage(), w));
    }

    public Product create(Long merchantId, CreateProductRequest req) {
        validatePrices(req.originalPrice(), req.salePrice());

        Product p = new Product();
        p.setMerchantId(merchantId);
        p.setTitle(req.title().trim());
        p.setDescription(normalizeDescription(req.description()));
        p.setOriginalPrice(req.originalPrice());
        p.setSalePrice(req.salePrice());
        p.setStock(req.stock());
        // 自增 id / created_at 由数据库与 MyBatis-Plus 自动填充返回，sold_count 显式给 0 便于前端直接使用
        p.setSoldCount(0);
        p.setStatus(req.status() == null ? 1 : req.status());
        productMapper.insert(p);
        return p;
    }

    public Product update(Long merchantId, Long id, UpdateProductRequest req) {
        validatePrices(req.originalPrice(), req.salePrice());

        // 非空字段 + id/merchant_id 条件：SQL 里自带归属校验，不用先查一次再改
        Product patch = new Product();
        patch.setTitle(req.title().trim());
        patch.setDescription(normalizeDescription(req.description()));
        patch.setOriginalPrice(req.originalPrice());
        patch.setSalePrice(req.salePrice());
        patch.setStock(req.stock());
        int affected = productMapper.update(patch, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, id)
                .eq(Product::getMerchantId, merchantId));
        if (affected == 0) {
            // 不存在和不是本店返回同一个错误，避免用 id 探测别家菜品
            throw new BizException(ResultCode.NOT_FOUND, "菜品不存在");
        }
        return requireOwned(merchantId, id);
    }

    public Product updateStatus(Long merchantId, Long id, int status) {
        Product patch = new Product();
        patch.setStatus(status);
        int affected = productMapper.update(patch, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, id)
                .eq(Product::getMerchantId, merchantId));
        if (affected == 0) {
            throw new BizException(ResultCode.NOT_FOUND, "菜品不存在");
        }
        return requireOwned(merchantId, id);
    }

    /** 写完后回读，把 updated_at 等数据库侧变化带给前端；同时再兜一次归属。 */
    private Product requireOwned(Long merchantId, Long id) {
        Product p = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .eq(Product::getId, id)
                .eq(Product::getMerchantId, merchantId));
        if (p == null) {
            throw new BizException(ResultCode.NOT_FOUND, "菜品不存在");
        }
        return p;
    }

    private void validatePrices(BigDecimal originalPrice, BigDecimal salePrice) {
        if (salePrice.compareTo(originalPrice) > 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "售价不能高于原价");
        }
    }

    private String normalizeDescription(String description) {
        return StringUtils.hasText(description) ? description.trim() : "";
    }
}
