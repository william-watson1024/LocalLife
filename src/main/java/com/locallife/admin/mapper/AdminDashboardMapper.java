package com.locallife.admin.mapper;

import com.locallife.admin.model.AdminDailyStat;
import com.locallife.admin.model.AdminDashboardStats;
import com.locallife.coupon.task.CouponTaskFail;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.settlement.entity.MerchantSettlement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端看板的聚合查询。
 * <p>
 * 所有表都在 {@code ds_default}（单表，不分片），每条 SQL 只扫一张表；
 * 不碰按 user_id 分片的 {@code orders}，也不把 64 张分片表拉进来。
 * <p>
 * 口径与常量：
 * <ul>
 *   <li>GMV / 已支付订单：{@code merchant_order.paid_at}，只计已支付的行；</li>
 *   <li>退款单：{@code refund_status} 非空；退款金额只计已退款终态
 *       （{@link PaymentRefund#DONE} 渠道退款 / {@link PaymentRefund#MANUAL_DONE} 人工确认退款）；</li>
 *   <li>待人工退款：{@link PaymentRefund#MANUAL}，与 {@code payment_refund.status} 同口径；</li>
 *   <li>待打款结算：{@link MerchantSettlement#STATUS_UNPAID}，金额取 {@code net_amount}（平台应结给商家）；</li>
 *   <li>发券失败待处理：{@link CouponTaskFail#OPEN}；对账待处理：{@link ReconDiff#WAIT}。</li>
 * </ul>
 * {@code status} 条件用实体常量拼进 SQL，避免魔法数字和口径漂移；这些都是编译期常量。
 */
@Mapper
public interface AdminDashboardMapper {

    /**
     * 订单读模型的一次性聚合：累计 GMV/支付/退款，今日 GMV/支付/退款，待人工退款数。
     * <p>
     * 今日边界是 {@code [todayStart, tomorrow)}，避免 {@code DATE(paid_at) = CURDATE()}
     * 让条件失去索引（虽然本表目前按 paid_at 没有独立索引，仍保持可下推的半开区间写法）。
     * 无匹配行时 SUM 由 COALESCE 兜成 0，COUNT 天然为 0，因此一定返回一行。
     */
    @Select("SELECT " +
            "COALESCE(SUM(CASE WHEN paid_at IS NOT NULL THEN pay_amount ELSE 0 END), 0) AS gmv, " +
            "COUNT(CASE WHEN paid_at IS NOT NULL THEN 1 END) AS paid_orders, " +
            "COUNT(CASE WHEN refund_status IS NOT NULL THEN 1 END) AS refund_orders, " +
            "COALESCE(SUM(CASE WHEN refund_status IN (" + PaymentRefund.DONE + ", " +
            PaymentRefund.MANUAL_DONE + ") THEN pay_amount ELSE 0 END), 0) AS refund_amount, " +
            "COALESCE(SUM(CASE WHEN paid_at >= #{todayStart} AND paid_at < #{tomorrow} " +
            "THEN pay_amount ELSE 0 END), 0) AS today_gmv, " +
            "COUNT(CASE WHEN paid_at >= #{todayStart} AND paid_at < #{tomorrow} THEN 1 END) " +
            "AS today_paid_orders, " +
            "COALESCE(SUM(CASE WHEN refund_status IN (" + PaymentRefund.DONE + ", " +
            PaymentRefund.MANUAL_DONE + ") AND refunded_at >= #{todayStart} " +
            "AND refunded_at < #{tomorrow} THEN pay_amount ELSE 0 END), 0) AS today_refund_amount, " +
            "COUNT(CASE WHEN refund_status = " + PaymentRefund.MANUAL +
            " THEN 1 END) AS pending_refund_count " +
            "FROM merchant_order")
    AdminDashboardStats selectOrderStats(@Param("todayStart") LocalDateTime todayStart,
                                         @Param("tomorrow") LocalDateTime tomorrow);

    /** 核销读模型的累计与今日聚合；今日按 {@code verified_at} 的半开区间。 */
    @Select("SELECT " +
            "COUNT(*) AS verified_orders, " +
            "COALESCE(SUM(pay_amount), 0) AS verified_amount, " +
            "COUNT(CASE WHEN verified_at >= #{todayStart} AND verified_at < #{tomorrow} THEN 1 END) " +
            "AS today_verified_orders " +
            "FROM merchant_verification")
    AdminDashboardStats selectVerificationStats(@Param("todayStart") LocalDateTime todayStart,
                                                @Param("tomorrow") LocalDateTime tomorrow);

    /** 待打款结算：金额用 net_amount（扣佣后的应结金额），不是 gross_amount。 */
    @Select("SELECT " +
            "COALESCE(SUM(net_amount), 0) AS pending_settlement_amount, " +
            "COUNT(*) AS pending_settlement_count " +
            "FROM merchant_settlement WHERE status = " + MerchantSettlement.STATUS_UNPAID)
    AdminDashboardStats selectPendingSettlement();

    /** 商家总数：含停用/待开业，是平台累计商家数，不是 C 端「在营」口径。 */
    @Select("SELECT COUNT(*) FROM merchant")
    long countMerchants();

    /** 用户总数：含被禁用账号与管理员账号，不做业务过滤。 */
    @Select("SELECT COUNT(*) FROM `user`")
    long countUsers();

    /** 定向发券待处理失败记录：coupon_task_fail.status = 0（CouponTaskFail.OPEN）。 */
    @Select("SELECT COUNT(*) FROM coupon_task_fail WHERE status = " + CouponTaskFail.OPEN)
    long countPendingCouponFails();

    /** 对账待处理差异：recon_diff.status = 0（ReconDiff.WAIT）。 */
    @Select("SELECT COUNT(*) FROM recon_diff WHERE status = " + ReconDiff.WAIT)
    long countPendingReconDiffs();

    /**
     * 支付趋势：按 {@code DATE(paid_at)} 分组，只返回有支付的日期。
     * 缺失日期由 Service 连续补 0，避免按天循环查询（N+1）。
     */
    @Select("SELECT DATE(paid_at) AS stat_date, COUNT(*) AS paid_orders, " +
            "COALESCE(SUM(pay_amount), 0) AS gmv " +
            "FROM merchant_order WHERE paid_at >= #{from} AND paid_at < #{to} " +
            "GROUP BY DATE(paid_at)")
    List<AdminDailyStat> selectPaidTrend(@Param("from") LocalDateTime from,
                                         @Param("to") LocalDateTime to);

    /** 核销趋势：按 {@code DATE(verified_at)} 分组，金额 SUM(pay_amount)。 */
    @Select("SELECT DATE(verified_at) AS stat_date, COUNT(*) AS verified_orders, " +
            "COALESCE(SUM(pay_amount), 0) AS verified_amount " +
            "FROM merchant_verification WHERE verified_at >= #{from} AND verified_at < #{to} " +
            "GROUP BY DATE(verified_at)")
    List<AdminDailyStat> selectVerificationTrend(@Param("from") LocalDateTime from,
                                                 @Param("to") LocalDateTime to);

    /**
     * 退款趋势：只计已退款终态（1 渠道退款 / 5 人工确认退款），按 {@code refunded_at} 落日期。
     * 退款失败/需人工没有 {@code refunded_at}，不应计入「已退金额」；
     * 人工确认退款现在也写 {@code refunded_at}，口径必须和 1 一起统计。
     */
    @Select("SELECT DATE(refunded_at) AS stat_date, " +
            "COALESCE(SUM(pay_amount), 0) AS refund_amount " +
            "FROM merchant_order WHERE refund_status IN (" + PaymentRefund.DONE + ", " +
            PaymentRefund.MANUAL_DONE + ") " +
            "AND refunded_at >= #{from} AND refunded_at < #{to} " +
            "GROUP BY DATE(refunded_at)")
    List<AdminDailyStat> selectRefundTrend(@Param("from") LocalDateTime from,
                                           @Param("to") LocalDateTime to);
}
