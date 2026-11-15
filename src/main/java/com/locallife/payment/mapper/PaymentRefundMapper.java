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
     * 顺手把 retry_count +1，这样「抢到了但进程挂了」也算消耗了一次机会。
     *
     * @return 1 抢到；0 被别人抢了，或者已经超过重试上限
     */
    @Update("UPDATE payment_refund SET status = 3, retry_count = retry_count + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND status IN (0, 2) AND retry_count < #{maxRetry}")
    int claim(@Param("id") Long id, @Param("maxRetry") int maxRetry);

    /** 发起路径的候选：待退款 / 失败重试，且已经安静了 before 以上 */
    @Select("SELECT * FROM payment_refund " +
            "WHERE status IN (0, 2) AND retry_count < #{maxRetry} AND updated_at < #{before} " +
            "ORDER BY updated_at LIMIT #{limit}")
    List<PaymentRefund> findToRefund(@Param("before") LocalDateTime before,
                                     @Param("maxRetry") int maxRetry,
                                     @Param("limit") int limit);

    /** 查询路径的候选：退款中，且已经安静了 before 以上（等渠道那边有结果） */
    @Select("SELECT * FROM payment_refund WHERE status = 3 AND updated_at < #{before} " +
            "ORDER BY updated_at LIMIT #{limit}")
    List<PaymentRefund> findToQuery(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
