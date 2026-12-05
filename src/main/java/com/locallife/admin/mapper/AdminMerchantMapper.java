package com.locallife.admin.mapper;

import com.locallife.admin.model.AdminMerchantStats;
import com.locallife.settlement.entity.MerchantSettlement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 管理端商家详情的聚合查询。
 * <p>
 * 全部按 {@code merchant_id} 过滤，每条 SQL 只扫一张默认库单表（{@code ds_default}），
 * 不碰按 user_id 分片的 {@code orders}，也不会广播 64 张分片表。
 * <p>
 * 口径与常量：
 * <ul>
 *   <li>商品：总数含下架；在售按 {@code product.status = 1}；</li>
 *   <li>GMV / 已支付订单：{@code merchant_order.paid_at} 非空，与看板同口径；</li>
 *   <li>已核销订单：{@code merchant_verification} 的笔数（结算归集的同源数据）；</li>
 *   <li>待打款：{@link MerchantSettlement#STATUS_UNPAID}，金额取 {@code net_amount}
 *       （扣佣后平台应结给商家的金额），与看板「待打款」同口径。</li>
 * </ul>
 * 聚合结果一定返回一行（COUNT 天然为 0，SUM 由 COALESCE 兜成 0），未参与查询的字段由
 * Service 统一兜成 0；{@code status} 常量拼进 SQL 避免魔法数字。
 */
@Mapper
public interface AdminMerchantMapper {

    /** 店内商品：总数 + 在售数，只扫 {@code product}。 */
    @Select("SELECT " +
            "COUNT(*) AS product_count, " +
            "COUNT(CASE WHEN status = 1 THEN 1 END) AS on_shelf_count " +
            "FROM product WHERE merchant_id = #{merchantId}")
    AdminMerchantStats selectProductStats(@Param("merchantId") Long merchantId);

    /** 员工数：只扫 {@code merchant_staff}，含禁用账号。 */
    @Select("SELECT COUNT(*) AS staff_count FROM merchant_staff WHERE merchant_id = #{merchantId}")
    AdminMerchantStats countStaff(@Param("merchantId") Long merchantId);

    /** 券模板数：只扫 {@code coupon_template}，含已下架的模板。 */
    @Select("SELECT COUNT(*) AS coupon_template_count " +
            "FROM coupon_template WHERE merchant_id = #{merchantId}")
    AdminMerchantStats countCouponTemplates(@Param("merchantId") Long merchantId);

    /**
     * 订单读模型聚合：已支付订单数与 GMV。
     * 已支付以 {@code paid_at} 非空为准（待支付/已取消行不计入），与看板口径一致。
     */
    @Select("SELECT " +
            "COUNT(CASE WHEN paid_at IS NOT NULL THEN 1 END) AS paid_order_count, " +
            "COALESCE(SUM(CASE WHEN paid_at IS NOT NULL THEN pay_amount ELSE 0 END), 0) AS gmv " +
            "FROM merchant_order WHERE merchant_id = #{merchantId}")
    AdminMerchantStats selectOrderStats(@Param("merchantId") Long merchantId);

    /** 核销笔数：只扫 {@code merchant_verification}，按 merchant_id 点查。 */
    @Select("SELECT COUNT(*) AS verified_order_count " +
            "FROM merchant_verification WHERE merchant_id = #{merchantId}")
    AdminMerchantStats countVerifications(@Param("merchantId") Long merchantId);

    /** 待打款账单：status = 0 的应结金额合计与笔数。 */
    @Select("SELECT " +
            "COALESCE(SUM(net_amount), 0) AS pending_settlement_amount, " +
            "COUNT(*) AS pending_settlement_count " +
            "FROM merchant_settlement WHERE merchant_id = #{merchantId} " +
            "AND status = " + MerchantSettlement.STATUS_UNPAID)
    AdminMerchantStats selectPendingSettlement(@Param("merchantId") Long merchantId);
}
