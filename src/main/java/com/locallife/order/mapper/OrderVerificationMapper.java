package com.locallife.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.order.entity.OrderVerification;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderVerificationMapper extends BaseMapper<OrderVerification> {

    // 账本快照不可变，待办只存订单号。两表使用同一分库算法。
    @Insert("INSERT INTO verification_outbox (order_no) VALUES (#{no})")
    int enqueue(@Param("no") String no);

    @Select("SELECT order_no, next_attempt_at FROM verification_outbox " +
            "WHERE next_attempt_at <= NOW() ORDER BY next_attempt_at, order_no LIMIT #{limit}")
    List<String> dueOrders(@Param("limit") int limit);

    // 短租约防止多实例同时领取，宕机或失败后自动到期，避免坏记录堵住队首。
    @Update("UPDATE verification_outbox SET next_attempt_at = DATE_ADD(NOW(), INTERVAL 60 SECOND) " +
            "WHERE order_no = #{no} AND next_attempt_at <= NOW()")
    int claim(@Param("no") String no);

    @Select("SELECT * FROM order_verification WHERE order_no = #{no}")
    OrderVerification snapshot(@Param("no") String no);

    @Delete("DELETE FROM verification_outbox WHERE order_no = #{no}")
    int acknowledge(@Param("no") String no);

    /**
     * 今日核销记录：只读核销表，不回表 join。
     * <p>
     * {@code merchant_id} 不是分片键，ShardingSphere 会广播到 64 张物理表；
     * 但这是单表广播，不是两张表 join 的笛卡尔积，每片只走
     * {@code idx_merchant_time (merchant_id, verified_at)}。
     */
    @Select("SELECT * FROM order_verification " +
            "WHERE merchant_id = #{merchantId} AND verified_at >= #{since} " +
            "ORDER BY verified_at DESC LIMIT 100")
    List<OrderVerification> selectToday(@Param("merchantId") Long merchantId,
                                        @Param("since") LocalDateTime since);

    /**
     * 读模型对账用：按 (verified_at, id) 游标翻页取最近几天的账本。
     * <p>
     * 这是唯一按时间跨分片扫的查询，走 {@code idx_verified_at}；只在启动和
     * 兜底周期执行，不在请求路径上。
     */
    @Select("SELECT * FROM order_verification " +
            "WHERE verified_at >= #{since} " +
            "AND (verified_at > #{cursorTime} OR (verified_at = #{cursorTime} AND id > #{cursorId})) " +
            "ORDER BY verified_at, id LIMIT #{limit}")
    List<OrderVerification> selectSince(@Param("since") LocalDateTime since,
                                        @Param("cursorTime") LocalDateTime cursorTime,
                                        @Param("cursorId") Long cursorId,
                                        @Param("limit") int limit);
}
