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
     * 只取关单需要的列，含定位写入分片的 user_id、多菜品回补所需的 items_json，
     * 以及管理端订单索引事件要用的 merchant_id / pay_amount / created_at。
     * 走 {@code idx_status_deadline (status, pay_deadline)}。
     */
    @Select("SELECT id, user_id, order_no, merchant_id, product_id, product_title, quantity, " +
            "original_amount, pay_amount, items_json, created_at FROM orders " +
            "WHERE status = 10 AND pay_deadline < #{before} " +
            "ORDER BY pay_deadline LIMIT #{limit}")
    List<Order> findExpired(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /**
     * 按 (user_id, order_no) 查并锁行。
     * <p>
     * {@code user_id} 是分片键，必须带——只有 order_no 的入口先用 {@code OrderUserIndex}
     * 把它换出来（Redis 索引或按单号查询），再用这个条件加锁。
     * <p>
     * 加锁读而不是普通 SELECT 的原因在 MySQL 默认 RR：普通 SELECT 读快照，会和后面
     * UPDATE 看到的最新状态不一致，出现「订单已关闭 + 钱已收 + 没有退款单」。
     */
    @Select("SELECT * FROM orders WHERE user_id = #{userId} AND order_no = #{orderNo} FOR UPDATE")
    Order selectByOrderNoForUpdate(@Param("userId") Long userId, @Param("orderNo") String orderNo);

    /** 按 (user_id, order_no) 只读查询。 */
    @Select("SELECT * FROM orders WHERE user_id = #{userId} AND order_no = #{orderNo}")
    Order selectByOrderNo(@Param("userId") Long userId, @Param("orderNo") String orderNo);

    /**
     * 索引缺失时只读找回 user_id。新单号按尾基因定位，历史单号保留只读探测。
     */
    @Select("SELECT * FROM orders WHERE order_no = #{orderNo} LIMIT 1")
    Order selectByOrderNoWithoutUser(@Param("orderNo") String orderNo);
}
