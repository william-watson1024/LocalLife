package com.locallife.order.readmodel;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 管理端全状态订单索引的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 写路径统一用 {@link #upsert(AdminOrderIndex)}：主键是 order_no，重复事件只会覆盖同一行。
 * 读路径只碰 {@code admin_order_index} 一张表；{@code orders} 按 user_id 分片，
 * 平台维度查全量订单会广播 64 张分片表，管理端因此走这份索引。
 * <p>
 * 索引在业务事务提交后写入，正常同步完成；写失败或进程中断时只记日志，不阻塞主流程。
 * 已支付之后的订单可在迁移 030 里从 {@code merchant_order} 回填；
 * 待支付/取消/超时没有补偿来源，丢失后需要从 orders 分片重建。
 */
@Mapper
public interface AdminOrderIndexMapper extends BaseMapper<AdminOrderIndex> {

    /**
     * 幂等写入。和 {@code merchant_order} 一样用 {@code VALUES(col)}：
     * MySQL 8.0.19+ 的 {@code AS new} 别名写法会被 ShardingSphere 5.5 的解析器拒绝。
     * <p>
     * 覆盖策略：
     * <ul>
     *   <li>{@code user_id} 和可空时间列用 COALESCE：缺少快照的事件不会把已有值抹掉；</li>
     *   <li>{@code order_status} 只允许向前：迟到的待支付/支付事件不能把已核销、退款中、已退款
     *       的行回退；取消/超时只覆盖仍为待支付的行；</li>
     *   <li>{@code refund_status} 只允许向前：1 已退款 / 5 已人工处理是终态，迟到的
     *       0 待退款事件不会把终态改回去；</li>
     *   <li>{@code updated_at} 每次写入刷新，用于判断索引是否还在同步。</li>
     * </ul>
     */
    @Insert("INSERT INTO admin_order_index " +
            "(order_no, user_id, merchant_id, product_title, quantity, pay_amount, order_status, " +
            "refund_status, refund_reason, items_json, created_at, paid_at, verified_at, closed_at, " +
            "refunded_at) " +
            "VALUES (#{orderNo}, #{userId}, #{merchantId}, #{productTitle}, #{quantity}, #{payAmount}, " +
            "#{orderStatus}, #{refundStatus}, #{refundReason}, #{itemsJson}, #{createdAt}, #{paidAt}, " +
            "#{verifiedAt}, #{closedAt}, #{refundedAt}) " +
            "ON DUPLICATE KEY UPDATE " +
            "merchant_id = VALUES(merchant_id), " +
            "user_id = COALESCE(VALUES(user_id), user_id), " +
            "product_title = VALUES(product_title), " +
            "quantity = VALUES(quantity), " +
            "pay_amount = VALUES(pay_amount), " +
            "order_status = CASE " +
            "WHEN order_status = VALUES(order_status) THEN order_status " +
            "WHEN order_status = 10 AND VALUES(order_status) IN (20, 30, 40, 50, 60, 70, 80) " +
            "THEN VALUES(order_status) " +
            "WHEN order_status = 20 AND VALUES(order_status) IN (50, 60, 70, 80) " +
            "THEN VALUES(order_status) " +
            "WHEN order_status = 70 AND VALUES(order_status) = 80 THEN 80 " +
            "ELSE order_status END, " +
            "refund_status = CASE " +
            "WHEN refund_status IN (1, 5) THEN refund_status " +
            "WHEN refund_status = 4 AND VALUES(refund_status) = 5 THEN 5 " +
            "WHEN refund_status = 4 THEN refund_status " +
            "WHEN VALUES(refund_status) = 0 AND refund_status IS NOT NULL THEN refund_status " +
            "ELSE COALESCE(VALUES(refund_status), refund_status) END, " +
            "refund_reason = COALESCE(VALUES(refund_reason), refund_reason), " +
            "items_json = COALESCE(VALUES(items_json), items_json), " +
            "created_at = COALESCE(VALUES(created_at), created_at), " +
            "paid_at = COALESCE(VALUES(paid_at), paid_at), " +
            "verified_at = COALESCE(VALUES(verified_at), verified_at), " +
            "closed_at = COALESCE(VALUES(closed_at), closed_at), " +
            "refunded_at = COALESCE(VALUES(refunded_at), refunded_at), " +
            "updated_at = CURRENT_TIMESTAMP")
    int upsert(AdminOrderIndex row);

    /**
     * 系统退款（关单到账 / 重复支付）结算后没有订单状态变更可复用：只刷新退款字段。
     * 用户退款会带订单快照走完整的 {@link #upsert(AdminOrderIndex)}。
     * <p>
     * {@code order_status} 只在 70 退款中时推进到 80，避免把已核销的订单误改成已退款。
     */
    @Update("UPDATE admin_order_index SET " +
            "refund_status = CASE WHEN refund_status IN (1, 5) THEN refund_status " +
            "ELSE #{refundStatus} END, " +
            "refund_reason = COALESCE(#{refundReason}, refund_reason), " +
            "refunded_at = COALESCE(#{refundedAt}, CURRENT_TIMESTAMP), " +
            "order_status = CASE WHEN order_status = 70 THEN 80 ELSE order_status END, " +
            "updated_at = CURRENT_TIMESTAMP WHERE order_no = #{orderNo}")
    int markRefundSettled(@Param("orderNo") String orderNo,
                          @Param("refundStatus") Integer refundStatus,
                          @Param("refundReason") String refundReason,
                          @Param("refundedAt") LocalDateTime refundedAt);

    /** 运营人工处理「需人工」退款单后，同步管理端的售后状态。 */
    @Update("UPDATE admin_order_index SET refund_status = 5, updated_at = CURRENT_TIMESTAMP " +
            "WHERE order_no = #{orderNo}")
    int markRefundManualDone(@Param("orderNo") String orderNo);
}
