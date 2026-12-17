package com.locallife.order.readmodel;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 读模型的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 这里的所有查询都只碰 {@code merchant_verification} 一张表：
 * {@code orders} 按 user_id 分片，按 merchant_id 查账本会广播 64 张分片表，
 * 商家维度（今日核销、核销流水、营收统计）因此统一走这份按 merchant_id 组织的读模型。
 * <p>
 * 读模型在核销事务提交后写入，正常是同步完成的；写失败或进程中断时靠持久化待办重试，
 * 所以极端情况下本表会短暂落后于账本，展示层需要提示「同步可能有延迟」。
 */
@Mapper
public interface MerchantVerificationMapper extends BaseMapper<MerchantVerification> {

    /**
     * 幂等写入。主键是 order_no，重复投递/重复对账只会覆盖成同一份数据。
     * <p>
     * 用 {@code VALUES(col)} 而不是 MySQL 8.0.19+ 的 {@code AS new} 别名写法：
     * 后者会被 ShardingSphere 5.5 的解析器当成未知语法。MySQL 8 里 VALUES() 只是弃用警告，仍然可用。
     */
    @Insert("INSERT INTO merchant_verification " +
            "(order_no, merchant_id, staff_id, verified_at, voucher_code, product_title, quantity, pay_amount, paid_at) " +
            "VALUES (#{orderNo}, #{merchantId}, #{staffId}, #{verifiedAt}, #{voucherCode}, #{productTitle}, " +
            "#{quantity}, #{payAmount}, #{paidAt}) " +
            "ON DUPLICATE KEY UPDATE merchant_id = VALUES(merchant_id), staff_id = VALUES(staff_id), " +
            "verified_at = VALUES(verified_at), voucher_code = VALUES(voucher_code), " +
            "product_title = VALUES(product_title), quantity = VALUES(quantity), " +
            "pay_amount = VALUES(pay_amount), paid_at = VALUES(paid_at), synced_at = CURRENT_TIMESTAMP")
    int upsert(MerchantVerification row);

    /** 商家今日核销：走 idx_merchant_time (merchant_id, verified_at)。 */
    @Select("SELECT * FROM merchant_verification " +
            "WHERE merchant_id = #{merchantId} AND verified_at >= #{since} " +
            "ORDER BY verified_at DESC LIMIT 100")
    List<MerchantVerification> selectToday(@Param("merchantId") Long merchantId,
                                           @Param("since") LocalDateTime since);

    /**
     * 经营数据总览：一条 SQL 同时算今日、近 7 天、累计，只扫本店在
     * {@code idx_merchant_time} 上的记录，不 join、不跨分片。
     * <p>
     * 今日从当天 00:00 起；近 7 天含今天，从 6 天前的 00:00 起；累计不加时间条件。
     * 金额一律 SUM(pay_amount)，没有记录时 COUNT 为 0、SUM 由 COALESCE 兜成 0。
     */
    @Select("SELECT " +
            "COUNT(*) AS total_count, " +
            "COALESCE(SUM(pay_amount), 0) AS total_amount, " +
            "COUNT(CASE WHEN verified_at >= #{todayStart} THEN 1 END) AS today_count, " +
            "COALESCE(SUM(CASE WHEN verified_at >= #{todayStart} THEN pay_amount ELSE 0 END), 0) AS today_amount, " +
            "COUNT(CASE WHEN verified_at >= #{weekStart} THEN 1 END) AS week_count, " +
            "COALESCE(SUM(CASE WHEN verified_at >= #{weekStart} THEN pay_amount ELSE 0 END), 0) AS week_amount " +
            "FROM merchant_verification WHERE merchant_id = #{merchantId}")
    MerchantVerificationSummary selectOverview(@Param("merchantId") Long merchantId,
                                               @Param("todayStart") LocalDateTime todayStart,
                                               @Param("weekStart") LocalDateTime weekStart);

    /**
     * 结算归集：某一天（{@code [from, to)}）各商家的已核销笔数与实付金额合计。
     * <p>
     * 只扫 {@code merchant_verification} 单表，按 verified_at 时间范围过滤后 GROUP BY merchant_id；
     * 没有核销记录的商家不会出现在结果里，结算生成时自然跳过（order_count = 0）。
     */
    @Select("SELECT merchant_id, COUNT(*) AS order_count, COALESCE(SUM(pay_amount), 0) AS gross_amount " +
            "FROM merchant_verification WHERE verified_at >= #{from} AND verified_at < #{to} " +
            "GROUP BY merchant_id")
    List<MerchantVerificationDaily> selectDailyAggregate(@Param("from") LocalDateTime from,
                                                         @Param("to") LocalDateTime to);

    /**
     * 某商家从 since 起的核销笔数与金额合计。结算页「本月核销」统计卡用，
     * 和账单生成解耦：即使当天账单还没生成，也能看到本月已核销的量。
     */
    @Select("SELECT COUNT(*) AS order_count, COALESCE(SUM(pay_amount), 0) AS gross_amount " +
            "FROM merchant_verification WHERE merchant_id = #{merchantId} AND verified_at >= #{since}")
    MerchantVerificationDaily selectTotalsSince(@Param("merchantId") Long merchantId,
                                                @Param("since") LocalDateTime since);

    /** 对账用：这一批单号里，读模型已经有了哪些。按主键点查，最多 batch 条。 */
    @Select("<script>SELECT order_no FROM merchant_verification WHERE order_no IN " +
            "<foreach collection='orderNos' item='no' open='(' separator=',' close=')'>#{no}</foreach>" +
            "</script>")
    List<String> selectExistingOrderNos(@Param("orderNos") List<String> orderNos);
}
