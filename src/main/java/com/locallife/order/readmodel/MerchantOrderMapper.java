package com.locallife.order.readmodel;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 商家订单读模型的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 写路径统一用 {@link #upsert(MerchantOrder)}：主键是 order_no，重复事件/重复补偿只会覆盖成
 * 同一行，不会产生重复订单。读路径只碰 {@code merchant_order} 一张表；
 * {@code orders} 按 user_id 分片，按 merchant_id 查账本会广播 64 张分片表，商家维度因此走这份副本。
 * <p>
 * 读模型在业务事务提交后写入，正常同步完成；写失败或进程中断时由
 * {@link MerchantOrderSyncJob} 从核销读模型补偿，极端情况下本表会短暂落后于账本。
 */
@Mapper
public interface MerchantOrderMapper extends BaseMapper<MerchantOrder> {

    /**
     * 幂等写入。用 {@code VALUES(col)} 而不是 MySQL 8.0.19+ 的 {@code AS new} 别名写法：
     * 后者会被 ShardingSphere 5.5 的解析器当成未知语法（和 merchant_verification 保持一致）。
     * <p>
     * 覆盖策略：
     * <ul>
     *   <li>{@code user_id} / 金额 / 时间用 COALESCE：核销补偿的 NULL 不会把支付事件写好的数据抹掉；</li>
     *   <li>订单状态只允许向前：迟到的支付事件不能把已核销/退款中的行改回 20；</li>
     *   <li>{@code synced_at} 每次写入刷新，用于判断读模型是否还在同步。</li>
     * </ul>
     */
    @Insert("INSERT INTO merchant_order " +
            "(order_no, merchant_id, user_id, product_title, quantity, items_json, original_amount, " +
            "discount_amount, pay_amount, order_status, refund_status, refund_reason, created_at, " +
            "paid_at, verified_at, refunded_at) " +
            "VALUES (#{orderNo}, #{merchantId}, #{userId}, #{productTitle}, #{quantity}, #{itemsJson}, " +
            "#{originalAmount}, #{discountAmount}, #{payAmount}, #{orderStatus}, #{refundStatus}, " +
            "#{refundReason}, #{createdAt}, #{paidAt}, #{verifiedAt}, #{refundedAt}) " +
            "ON DUPLICATE KEY UPDATE " +
            "merchant_id = VALUES(merchant_id), " +
            "user_id = COALESCE(VALUES(user_id), user_id), " +
            "product_title = VALUES(product_title), " +
            "quantity = VALUES(quantity), " +
            "items_json = COALESCE(VALUES(items_json), items_json), " +
            "original_amount = COALESCE(VALUES(original_amount), original_amount), " +
            "discount_amount = COALESCE(VALUES(discount_amount), discount_amount), " +
            "pay_amount = VALUES(pay_amount), " +
            "order_status = CASE " +
            "WHEN VALUES(order_status) = 20 AND order_status IN (60, 70, 80) THEN order_status " +
            "WHEN VALUES(order_status) = 60 AND order_status IN (70, 80) THEN order_status " +
            "WHEN VALUES(order_status) = 70 AND order_status = 80 THEN order_status " +
            "ELSE VALUES(order_status) END, " +
            "refund_status = COALESCE(VALUES(refund_status), refund_status), " +
            "refund_reason = COALESCE(VALUES(refund_reason), refund_reason), " +
            "created_at = COALESCE(VALUES(created_at), created_at), " +
            "paid_at = COALESCE(VALUES(paid_at), paid_at), " +
            "verified_at = COALESCE(VALUES(verified_at), verified_at), " +
            "refunded_at = COALESCE(VALUES(refunded_at), refunded_at), " +
            "synced_at = CURRENT_TIMESTAMP")
    int upsert(MerchantOrder row);

    /**
     * 系统退款（关单到账 / 重复支付）结算后没有订单对象可复用：只刷新退款字段。
     * 用户退款会带订单走完整的 {@link #upsert(MerchantOrder)}。
     * <p>
     * {@code order_status} 只在 70 退款中时推进到 80，避免把已核销的订单误改成已退款。
     */
    @Update("UPDATE merchant_order SET refund_status = #{refundStatus}, refund_reason = #{refundReason}, " +
            "refunded_at = COALESCE(#{refundedAt}, CURRENT_TIMESTAMP), " +
            "order_status = CASE WHEN order_status = 70 THEN 80 ELSE order_status END, " +
            "synced_at = CURRENT_TIMESTAMP WHERE order_no = #{orderNo}")
    int markRefundSettled(@Param("orderNo") String orderNo,
                          @Param("refundStatus") Integer refundStatus,
                          @Param("refundReason") String refundReason,
                          @Param("refundedAt") LocalDateTime refundedAt);

    /** 运营人工处理「需人工」退款单后，同步商户侧的售后状态。 */
    @Update("UPDATE merchant_order SET refund_status = 5, synced_at = CURRENT_TIMESTAMP " +
            "WHERE order_no = #{orderNo}")
    int markRefundManualDone(@Param("orderNo") String orderNo);

    /**
     * 补偿用：最近的一批核销读模型。这里只碰 {@code merchant_verification} 单表，
     * 不扫 orders 分片；是否已有 merchant_order 由下一段点查判断。
     */
    @Select("SELECT order_no, merchant_id, product_title, quantity, pay_amount, paid_at, verified_at " +
            "FROM merchant_verification ORDER BY verified_at DESC, order_no DESC LIMIT #{limit}")
    List<MerchantOrder> selectRecentVerified(@Param("limit") int limit);

    /** 补偿用：这一批单号在 merchant_order 里的订单状态。按主键点查，最多 batch 条。 */
    @Select("<script>SELECT order_no, order_status FROM merchant_order WHERE order_no IN " +
            "<foreach collection='orderNos' item='no' open='(' separator=',' close=')'>#{no}</foreach>" +
            "</script>")
    List<MerchantOrder> selectExistingStatuses(@Param("orderNos") List<String> orderNos);
}
