package com.locallife.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderService.OrderSearchItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    @Select("""
            <script>
            SELECT o.order_no, o.status, o.product_title, m.name AS merchant_name,
                   o.quantity, o.pay_amount, o.created_at, o.paid_at, o.verified_at
            FROM orders o LEFT JOIN merchant m ON m.id = o.merchant_id
            WHERE o.user_id = #{userId}
            <if test="status != null">AND o.status = #{status}</if>
            <if test="keyword != null">
              AND (o.product_title LIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'
                   OR m.name LIKE CONCAT('%', #{keyword}, '%') ESCAPE '!')
            </if>
            <if test="merchantName != null">
              AND m.name LIKE CONCAT('%', #{merchantName}, '%') ESCAPE '!'
            </if>
            <if test="paidFrom != null">AND o.paid_at &gt;= #{paidFrom}</if>
            <if test="paidTo != null">AND o.paid_at &lt; #{paidTo}</if>
            <if test="paidOrder">AND o.paid_at IS NOT NULL</if>
            ORDER BY
            <if test="paidOrder">o.paid_at DESC,</if>
            o.created_at DESC, o.id DESC
            </script>
            """)
    Page<OrderSearchItem> searchMine(
            Page<OrderSearchItem> page, @Param("userId") Long userId,
            @Param("status") Integer status, @Param("keyword") String keyword,
            @Param("merchantName") String merchantName,
            @Param("paidFrom") LocalDateTime paidFrom, @Param("paidTo") LocalDateTime paidTo,
            @Param("paidOrder") boolean paidOrder);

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

    /**
     * 按订单号查并**锁住这一行**（{@code SELECT ... FOR UPDATE}）。
     * <p>
     * 支付回调必须用它来读订单。原因在 MySQL 默认的 RR 隔离级别：
     * 普通 SELECT 读的是事务第一次读时建立的快照，而 UPDATE 判断条件用的是最新已提交的数据。
     * 两者可能不一致，于是出现这种鬼故事：
     * <pre>
     *   ① 普通 SELECT            → 读到 10（待支付，快照）
     *   ② 另一个事务把它关掉并提交
     *   ③ UPDATE ... WHERE status = 10 → 看到 40，返回 0 行
     *   ④ 再次普通 SELECT        → 仍然读到 10（还是那个快照）
     * </pre>
     * 结果就是「订单已关闭 + 钱已收 + 没有退款单」。
     * 加锁读拿到的是最新已提交值，并且让关单任务在这一行上排队，两条路径被串行化。
     */
    @Select("SELECT * FROM orders WHERE order_no = #{orderNo} FOR UPDATE")
    Order selectByOrderNoForUpdate(@Param("orderNo") String orderNo);

    /**
     * 按券码查并**锁住这一行**，核销专用。
     * <p>
     * 两个店员同时刷同一张券时，后到的如果不加锁，RR 快照可能还读到 20，
     * 于是两个人各插一条核销记录、各改一次状态。加锁后第二个请求排队，
     * 等第一个提交后读到 60，走幂等分支返回「已核销」。
     */
    @Select("SELECT * FROM orders WHERE voucher_code = #{code} FOR UPDATE")
    Order selectByVoucherCodeForUpdate(@Param("code") String code);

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
