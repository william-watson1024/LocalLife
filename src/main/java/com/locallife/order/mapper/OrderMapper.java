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
     * 只取关单需要的列，含定位写入分片的 user_id。
     * 走 {@code idx_status_deadline (status, pay_deadline)}。
     */
    @Select("SELECT id, user_id, order_no, product_id, quantity FROM orders " +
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

    /**
     * 今日核销记录：以核销记录表为准 join 回订单，按核销时间倒序。
     * <p>
     * 走 {@code order_verification.idx_merchant_time (merchant_id, verified_at)}；
     * 结果行里带 orders.verified_at，和 v.verified_at 是同一次核销写入的同一个值。
     */
    @Select("SELECT o.* FROM orders o " +
            "JOIN order_verification v ON v.order_no = o.order_no " +
            "WHERE v.merchant_id = #{merchantId} AND v.verified_at >= #{since} " +
            "ORDER BY v.verified_at DESC LIMIT 100")
    List<Order> selectVerifiedToday(@Param("merchantId") Long merchantId,
                                    @Param("since") LocalDateTime since);
}
