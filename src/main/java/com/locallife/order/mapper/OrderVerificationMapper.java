package com.locallife.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.order.entity.OrderVerification;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderVerificationMapper extends BaseMapper<OrderVerification> {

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
}
