package com.locallife.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.payment.entity.PaymentRefund;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface PaymentRefundMapper extends BaseMapper<PaymentRefund> {

    /**
     * 抢占一条待退款记录：谁把这行从「待退款 / 失败」改成「退款中」，谁就去调渠道。
     * <p>
     * 顺手做两件事：
     * <ul>
     *   <li>{@code retry_count + 1}：抢到了但进程挂了也算消耗一次机会；</li>
     *   <li>{@code next_check_at = now + firstDelay}：万一没等到响应就挂了，
     *       这一行会在延迟之后被查询路径捡起来，而不是永远卡着。</li>
     * </ul>
     *
     * @return 1 抢到；0 被别人抢了，或者已经超过重试上限
     */
    @Update("UPDATE payment_refund SET status = 3, retry_count = retry_count + 1, " +
            "next_check_at = DATE_ADD(NOW(), INTERVAL #{firstDelaySeconds} SECOND), updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND id = #{id} AND status IN (0, 2) AND retry_count < #{maxRetry}")
    int claim(@Param("id") Long id,
              @Param("orderNo") String orderNo,
              @Param("maxRetry") int maxRetry,
              @Param("firstDelaySeconds") int firstDelaySeconds);

    /**
     * 结算前锁住退款单：渠道成功后，发起路径和查询路径可能同时走到结算，
     * 先锁行再判断状态，保证同一条退款只结算一次。
     * <p>
     * {@code order_no} 是分片键：{@code payment_refund} 跟着订单按订单号分片，
     * 只按 id 查会广播到 64 张表，而这里还要 {@code FOR UPDATE}。
     */
    @Select("SELECT * FROM payment_refund WHERE order_no = #{orderNo} AND id = #{id} FOR UPDATE")
    PaymentRefund selectByIdForUpdate(@Param("id") Long id, @Param("orderNo") String orderNo);

    @Select("SELECT * FROM payment_refund WHERE order_no = #{orderNo} AND id = #{id}")
    PaymentRefund selectByOrderNoAndId(@Param("orderNo") String orderNo, @Param("id") Long id);

    /**
     * 订单详情页的售后进度：只认用户主动退款，取该订单最新一条。
     * <p>
     * {@code order_no} 是分片键，按它点查只落到这一单所在的表，不会广播 64 张。
     */
    @Select("SELECT * FROM payment_refund WHERE order_no = #{orderNo} " +
            "AND reason = 'USER_CANCEL' ORDER BY id DESC LIMIT 1")
    PaymentRefund selectLatestUserRefund(@Param("orderNo") String orderNo);

    /**
     * 人工终态兜底：该订单最新一条「需人工」退款单，不限原因。
     * <p>
     * 用户退款优先按「订单 70 + 最新用户退款单 4」走完整结算；
     * 系统退款（关单到账/重复支付）没有订单状态变更，用这条按 {@code order_no}（分片键）
     * 点查要终结的那一行，避免按 id 更新广播到 64 张分片表。
     */
    @Select("SELECT * FROM payment_refund WHERE order_no = #{orderNo} AND status = 4 " +
            "ORDER BY id DESC LIMIT 1")
    PaymentRefund selectLatestManualRefund(@Param("orderNo") String orderNo);

    /**
     * 运营确认已线下退款：把该订单下 status = 4 的记录推进到 5，同时写 {@code refunded_at}
     * 并清掉自动流程留下的错误/排期（5 是终态，不该再被任务捞起来）。
     * <p>
     * {@code order_no} 是 {@code payment_refund} 的分片键：按 id 更新会广播到 64 张表，
     * 按 order_no 只落到这一单所在的表。条件里带 {@code status = 4} 做乐观判断，
     * 重复点击/并发调用只有第一次会更新成功。
     *
     * @return 受影响行数；0 表示没有可标记的单（不存在、已处理，或状态已不在 4）
     */
    @Update("UPDATE payment_refund SET status = 5, refunded_at = #{refundedAt}, last_error = NULL, " +
            "settle_fail_count = 0, next_check_at = NULL, updated_at = NOW() " +
            "WHERE order_no = #{orderNo} AND id = #{id} AND status = 4")
    int markManualRefunded(@Param("orderNo") String orderNo,
                           @Param("id") Long id,
                           @Param("refundedAt") LocalDateTime refundedAt);

    /** 发起路径的候选：待退款 / 失败重试，且已经安静了 before 以上 */
    @Select("SELECT * FROM payment_refund " +
            "WHERE status IN (0, 2) AND retry_count < #{maxRetry} AND updated_at < #{before} " +
            "ORDER BY updated_at LIMIT #{limit}")
    List<PaymentRefund> findToRefund(@Param("before") LocalDateTime before,
                                     @Param("maxRetry") int maxRetry,
                                     @Param("limit") int limit);

    /**
     * 查询路径的候选：退款中，且已经到点。
     * <p>
     * 按 {@code next_check_at} 排序而不是 {@code updated_at}：查过一次没结果的记录，
     * 下次查询时间被推后，自然会排到队尾，不会永远占着前 batchSize 个名额把后面的记录饿死。
     */
    @Select("SELECT * FROM payment_refund WHERE status = 3 " +
            "AND (next_check_at IS NULL OR next_check_at <= #{now}) " +
            "ORDER BY next_check_at, id LIMIT #{limit}")
    List<PaymentRefund> findToQuery(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
