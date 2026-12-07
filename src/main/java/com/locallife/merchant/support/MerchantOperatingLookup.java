package com.locallife.merchant.support;

import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.service.MerchantLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * {@link MerchantLookup} 的 merchant 侧实现：product 只依赖端口，状态判断仍在商家数据这边。
 */
@Component
@RequiredArgsConstructor
public class MerchantOperatingLookup implements MerchantLookup {

    private final MerchantMapper merchantMapper;

    @Override
    public boolean isOperating(Long merchantId) {
        Merchant merchant = merchantId == null ? null : merchantMapper.selectById(merchantId);
        return merchant != null
                && merchant.getStatus() != null
                && merchant.getStatus() == 1
                && merchant.getOpenStatus() != null
                && merchant.getOpenStatus() == 1;
    }
}
