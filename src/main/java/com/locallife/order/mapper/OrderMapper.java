package com.locallife.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.order.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /**
     * 兜底扫描：截止时间早于 before、还停在待支付的订单。
     * <p>
     * 只取关单要用的四列——整行带出来对回补库存没有帮助，只会让扫描变重。
     * 走 {@code idx_status_deadline (status, pay_deadline)}。
     */
    @Select("SELECT id, order_no, product_id, quantity FROM orders " +
            "WHERE status = 10 AND pay_deadline < #{before} " +
            "ORDER BY pay_deadline LIMIT #{limit}")
    List<Order> findExpired(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
