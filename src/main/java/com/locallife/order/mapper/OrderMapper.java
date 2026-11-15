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
}
