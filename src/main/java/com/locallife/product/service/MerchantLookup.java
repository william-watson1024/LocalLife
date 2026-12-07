package com.locallife.product.service;

/**
 * 商品模块需要的商家状态端口。
 * <p>
 * 只暴露「这家店是否营业」，不把 merchant 的实体和 Mapper 带进 product；
 * 实现由 merchant 模块提供。
 */
public interface MerchantLookup {

    /** 商家存在、账号正常且营业中才返回 true；null/缺失状态按 false。 */
    boolean isOperating(Long merchantId);
}
