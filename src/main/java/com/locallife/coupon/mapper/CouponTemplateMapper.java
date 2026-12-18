package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.CouponTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface CouponTemplateMapper extends BaseMapper<CouponTemplate> {

    @Select("SELECT id FROM coupon_detail_index WHERE id = 1 FOR UPDATE")
    Integer lockDetailIndex();

    @Select("SELECT COALESCE(MAX(id), 0) FROM coupon_template WHERE sale_mode = 2")
    long maxFlashId();

    @Select("SELECT id FROM coupon_template WHERE sale_mode = 2 AND id <= #{maxId}")
    List<Long> flashIdsThrough(@Param("maxId") long maxId);

    /**
     * 扣减发行量：把「还能不能发」的判断挪进 WHERE，用影响行数判断结果。
     * <p>
     * 为什么不能「先 select 判断、再 update」：两个请求可以同时读到 {@code issued_count = total_count - 1}，
     * 然后各自 +1，双双成功——这就是超发。
     * <p>
     * 单条 UPDATE 由 InnoDB 的行锁保证串行：第二个请求拿到锁时重新计算 WHERE，条件已不成立，返回 0 行。
     * 所以「是否发得出去」只由这一句决定，调用方只需要看返回值。
     *
     * @return 1 扣减成功；0 已发完或模板已下架
     */
    @Update("UPDATE coupon_template SET issued_count = issued_count + 1 " +
            "WHERE id = #{templateId} AND status = 1 AND sale_mode = 1 AND issued_count < total_count")
    int deductIssuedCount(@Param("templateId") Long templateId);

    /**
     * 秒杀消息落库时的条件扣减：比普通领券多了 sale_mode 和时间窗。
     * <p>
     * consumer 拿到消息时活动可能已经被商家下架或已结束，这里再挡一次；
     * 0 行不是异常，是「这次领取不能发了」，由调用方把 claim 置失败。
     */
    @Update("UPDATE coupon_template SET issued_count = issued_count + 1 " +
            "WHERE id = #{templateId} AND status = 1 AND sale_mode = 2 " +
            "AND issued_count < total_count " +
            "AND (start_at IS NULL OR start_at <= NOW()) " +
            "AND (end_at IS NULL OR end_at > NOW())")
    int deductIssuedCountForSeckill(@Param("templateId") Long templateId);

    @Update("UPDATE coupon_template SET issued_count = issued_count + #{count} " +
            "WHERE id = #{templateId} AND status = 1 AND sale_mode = 2 " +
            "AND issued_count + #{count} <= total_count " +
            "AND (start_at IS NULL OR start_at <= NOW()) " +
            "AND (end_at IS NULL OR end_at > NOW())")
    int deductIssuedCountForSeckillBatch(@Param("templateId") Long templateId,
                                         @Param("count") int count);

    /** 定向券单条扣减：V1 和分发阶段的兜底，sale_mode=3 才允许。 */
    @Update("UPDATE coupon_template SET issued_count = issued_count + 1 " +
            "WHERE id = #{templateId} AND status = 1 AND sale_mode = 3 " +
            "AND issued_count < total_count")
    int deductIssuedCountForTask(@Param("templateId") Long templateId);

    /** V2 批量预扣：整批一次成功；不足时由调用方按剩余量拆小批。 */
    @Update("UPDATE coupon_template SET issued_count = issued_count + #{count} " +
            "WHERE id = #{templateId} AND status = 1 AND sale_mode = 3 " +
            "AND issued_count + #{count} <= total_count")
    int reserveIssuedCount(@Param("templateId") Long templateId, @Param("count") int count);

    /** 回补：失败、取消、批次重试时把多预扣的库存退回去。 */
    @Update("UPDATE coupon_template SET issued_count = issued_count - #{count} " +
            "WHERE id = #{templateId} AND sale_mode = 3 AND issued_count >= #{count}")
    int releaseIssuedCount(@Param("templateId") Long templateId, @Param("count") int count);

    @Select("SELECT GREATEST(total_count - issued_count, 0) FROM coupon_template WHERE id = #{templateId}")
    Integer remainingCount(@Param("templateId") Long templateId);
}
