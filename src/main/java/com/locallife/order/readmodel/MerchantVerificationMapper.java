package com.locallife.order.readmodel;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 读模型的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 */
@Mapper
public interface MerchantVerificationMapper {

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

    /** 对账用：这一批单号里，读模型已经有了哪些。按主键点查，最多 batch 条。 */
    @Select("<script>SELECT order_no FROM merchant_verification WHERE order_no IN " +
            "<foreach collection='orderNos' item='no' open='(' separator=',' close=')'>#{no}</foreach>" +
            "</script>")
    List<String> selectExistingOrderNos(@Param("orderNos") List<String> orderNos);
}
