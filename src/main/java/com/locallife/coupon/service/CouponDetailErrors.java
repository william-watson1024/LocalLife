package com.locallife.coupon.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;

/**
 * 券详情的统一错误：不存在与“暂时不可用”。
 * <p>
 * 缓存层、锁层与查询层都要抛同一组错误码，集中在这里避免三处各写一遍文案。
 */
final class CouponDetailErrors {

    private CouponDetailErrors() {}

    static BizException notFound() {
        return new BizException(ResultCode.NOT_FOUND, "秒杀活动不存在");
    }

    static BizException retry() {
        return new BizException(ResultCode.SYSTEM_ERROR, "活动详情暂时不可用，请稍后再试");
    }
}
