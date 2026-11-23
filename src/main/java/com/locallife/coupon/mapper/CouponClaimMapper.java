package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.CouponClaim;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CouponClaimMapper extends BaseMapper<CouponClaim> {

    /** 按幂等键查一次领取的最终结果；没有说明 consumer 还没处理或失败重试中。 */
    default CouponClaim selectByClaimId(Long userId, String claimId) {
        return selectOne(new LambdaQueryWrapper<CouponClaim>()
                .eq(CouponClaim::getUserId, userId)
                .eq(CouponClaim::getClaimId, claimId));
    }
}
