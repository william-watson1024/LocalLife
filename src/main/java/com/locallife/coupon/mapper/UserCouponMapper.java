package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.UserCoupon;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserCouponMapper extends BaseMapper<UserCoupon> {

    /**
     * 锁券：把「还没用、没过期、是本人的」三个条件都放进 WHERE。
     * <p>
     * 订单取消时 {@code OrderService.cancel} 用 {@code status = 1} 反向释放，两边靠同一个状态位对齐。
     *
     * @return 1 锁定成功；0 已被别的订单抢走 / 已过期 / 不是本人
     */
    @Update("UPDATE user_coupon SET status = 1, order_no = #{orderNo} " +
            "WHERE id = #{id} AND user_id = #{userId} AND status = 0 AND expire_at > NOW()")
    int lock(@Param("id") Long id, @Param("userId") Long userId, @Param("orderNo") String orderNo);
}
