package com.locallife.order.aftersale;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 用户售后原因的存取。表在 {@code ds_default}（不分片），一条 SQL 就是一次点查。
 * <p>
 * 写路径只有 {@link #upsert(OrderAfterSale)}：唯一键 {@code uk_order} 兜底，
 * 重复提交/重复事件只会覆盖原因，不会产生第二行。
 * <p>
 * 用 {@code VALUES(col)} 而不是 MySQL 8.0.19+ 的别名写法：和 merchant_order upsert 保持一致，
 * ShardingSphere 5.5 的解析器对前者更稳。
 */
@Mapper
public interface OrderAfterSaleMapper extends BaseMapper<OrderAfterSale> {

    @Insert("INSERT INTO order_after_sale " +
            "(order_no, user_id, merchant_id, refund_id, reason_code, reason_text) " +
            "VALUES (#{orderNo}, #{userId}, #{merchantId}, #{refundId}, #{reasonCode}, #{reasonText}) " +
            "ON DUPLICATE KEY UPDATE reason_code = VALUES(reason_code), " +
            "reason_text = VALUES(reason_text)")
    int upsert(OrderAfterSale row);

    /** 一单一条，按唯一键点查。 */
    @Select("SELECT * FROM order_after_sale WHERE order_no = #{orderNo}")
    OrderAfterSale selectByOrderNo(@Param("orderNo") String orderNo);
}
