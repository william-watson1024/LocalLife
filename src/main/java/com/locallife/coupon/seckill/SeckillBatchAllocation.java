package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.UserCoupon;

import java.util.List;

/** 一批候选消息的分配结果：失败领取记录、成功领取记录和待插入的用户券。 */
record SeckillBatchAllocation(List<CouponClaim> failed, List<CouponClaim> succeeded,
                              List<UserCoupon> coupons) {
}
