package com.locallife.order.mapper;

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
}
