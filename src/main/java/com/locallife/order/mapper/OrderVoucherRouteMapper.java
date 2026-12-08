package com.locallife.order.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface OrderVoucherRouteMapper {

    record Route(Long userId, String orderNo) {}

    @Insert("INSERT INTO order_voucher_route (voucher_code, user_id, order_no) " +
            "VALUES (#{code}, #{userId}, #{orderNo})")
    void insert(@Param("code") String code, @Param("userId") Long userId, @Param("orderNo") String orderNo);

    @Select("SELECT user_id, order_no FROM order_voucher_route WHERE voucher_code = #{code}")
    Route find(@Param("code") String code);

    /** 释放没写进订单的占位号；只影响本次刚插入、尚未被任何订单引用的行。 */
    @Delete("DELETE FROM order_voucher_route WHERE voucher_code = #{code}")
    int deleteByCode(@Param("code") String code);
}
