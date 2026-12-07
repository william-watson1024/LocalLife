package com.locallife.review.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 商家存在性校验。
 * <p>
 * 不复用 {@code MerchantService.detail} 的「营业中」过滤：评价是历史公开数据，
 * 店铺停业后评价仍应可读，否则列表会跟着 404。
 */
@Service
@RequiredArgsConstructor
public class ReviewMerchantGuard {

    private final MerchantMapper merchantMapper;

    public void requireExists(Long merchantId) {
        if (merchantId == null || merchantId <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "商家 id 不正确");
        }
        if (merchantMapper.selectById(merchantId) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
    }
}
