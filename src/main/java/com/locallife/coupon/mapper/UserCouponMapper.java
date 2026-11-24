package com.locallife.coupon.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.entity.UserCoupon;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

@Mapper
public interface UserCouponMapper extends BaseMapper<UserCoupon> {

    /** 同一根任务只发一张：重试/续传/消息重投都靠它兜底。 */
    @Select("SELECT COUNT(*) FROM user_coupon WHERE root_task_id = #{rootTaskId} " +
            "AND user_id = #{userId}")
    int countByRootUser(@Param("rootTaskId") Long rootTaskId, @Param("userId") Long userId);

    @Select("<script>SELECT user_id FROM user_coupon WHERE root_task_id = #{rootTaskId} " +
            "AND user_id IN <foreach collection='userIds' item='id' open='(' separator=',' close=')'>" +
            "#{id}</foreach></script>")
    List<Long> selectExistingRootUsers(@Param("rootTaskId") Long rootTaskId,
                                       @Param("userIds") List<Long> userIds);

    @Select("<script>SELECT user_id AS userId, COUNT(*) AS cnt FROM user_coupon " +
            "WHERE template_id = #{templateId} AND user_id IN " +
            "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>" +
            "#{id}</foreach> GROUP BY user_id</script>")
    List<Map<String, Object>> selectTemplateCounts(@Param("templateId") Long templateId,
                                                   @Param("userIds") List<Long> userIds);

    /** 批次已落库数；stage 丢失时用于结算库存（会广播 64 片，只在中断路径调用）。 */
    @Select("SELECT COUNT(*) FROM user_coupon WHERE task_id = #{taskId} AND batch_no = #{batchNo}")
    int countByTaskBatch(@Param("taskId") Long taskId, @Param("batchNo") int batchNo);

    /** 按分片分组后调用；组内 user_id 同片，避免一条 SQL 跨 64 张表。 */
    @Insert("<script>INSERT INTO user_coupon " +
            "(id, user_id, template_id, merchant_id, threshold_amount, discount_amount, " +
            "status, order_no, task_id, root_task_id, batch_no, expire_at, created_at, used_at) VALUES " +
            "<foreach collection='list' item='c' separator=','>" +
            "(#{c.id}, #{c.userId}, #{c.templateId}, #{c.merchantId}, #{c.thresholdAmount}, " +
            "#{c.discountAmount}, #{c.status}, NULL, #{c.taskId}, #{c.rootTaskId}, #{c.batchNo}, " +
            "#{c.expireAt}, NOW(), NULL)</foreach></script>")
    int insertBatch(@Param("list") List<UserCoupon> list);


    default UserCoupon selectOwned(Long userId, Long couponId) {
        return selectOne(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getId, couponId));
    }

    /**
     * 锁券：把「还没用、没过期、是本人的」三个条件都放进 WHERE。
     * <p>
     * 订单取消时 {@code OrderService.cancel} 用 {@code status = 1} 反向释放，两边靠同一个状态位对齐。
     *
     * @return 1 锁定成功；0 已被别的订单抢走 / 已过期 / 不是本人
     */
    @Update("UPDATE user_coupon SET status = 1, order_no = #{orderNo} " +
            "WHERE id = #{id} AND user_id = #{userId} AND status = 0 AND expire_at > NOW()")
    int lock(@Param("id") Long id, @Param("userId") Long userId, @Param("orderNo") String orderNo);

    /**
     * 用券：订单支付成功时把锁定的券转成已使用。
     * <p>
     * 只认 {@code status = 1}。重复回调第二次进来时券已经是 2，这里返回 0 是正常结果，
     * 不需要也不应该拦错。{@code order_no} 故意不清空——留着才能回答「这张券用在哪张单上」。
     * <p>
     * {@code user_id} 不是业务条件，是**分片键**：{@code user_coupon} 按 user_id 分库分表，
     * 只按 order_no 更新会广播到全部分片。
     *
     * @return 1 本次真正把券用掉；0 券不处于锁定态（或订单本来就没用券）
     */
    @Update("UPDATE user_coupon SET status = 2, used_at = NOW() " +
            "WHERE user_id = #{userId} AND order_no = #{orderNo} AND status = 1")
    int markUsed(@Param("orderNo") String orderNo, @Param("userId") Long userId);

    /**
     * 过期清扫：把「还没用且已经过期」的券推进到已过期。
     * <p>
     * 只碰 {@code status = 0}。被订单锁住的券（1）不归它管——那张券要么随支付变成 2，
     * 要么在关单时由 {@code OrderService.releaseCoupon} 判过期后落到 3。
     * 跨片只读候选，写入按券的归属用户定位物理片。
     *
     * @return 本轮最早过期的券
     */
    @Select("SELECT id, user_id FROM user_coupon WHERE status = 0 AND expire_at <= NOW() " +
            "ORDER BY expire_at, id LIMIT #{limit}")
    List<UserCoupon> findExpired(@Param("limit") int limit);

    @Update("UPDATE user_coupon SET status = 3 " +
            "WHERE user_id = #{userId} AND id = #{id} AND status = 0 AND expire_at <= NOW()")
    int expire(@Param("userId") Long userId, @Param("id") Long id);

    /**
     * 用户退款成功：把这张券按是否过期退回去。
     * <p>
     * 认 {@code status = 1}（已锁定）和 {@code 2}（支付时已使用）。
     * 支付回调极端情况下没把 1 推成 2 时，退款仍要能把券退回；
     * 订单退款和券回退在同一个事务里，券已过期就落到 3，未过期回到 0。
     * <p>
     * {@code user_id} 是分片键，见 {@link #markUsed}。
     *
     * @return 1 本次真正退回；0 订单没用券，或券已不在锁定/已使用态
     */
    @Update("UPDATE user_coupon SET " +
            "status = CASE WHEN expire_at > NOW() THEN 0 ELSE 3 END, " +
            "order_no = NULL, used_at = NULL " +
            "WHERE user_id = #{userId} AND order_no = #{orderNo} AND status IN (1, 2)")
    int releaseAfterRefund(@Param("orderNo") String orderNo, @Param("userId") Long userId);
}
