package com.locallife.coupon.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.task.CouponTaskFail;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface CouponTaskFailMapper extends BaseMapper<CouponTaskFail> {

    @Select("SELECT COUNT(*) FROM coupon_task_fail WHERE task_id = #{taskId} AND status = 0")
    int countOpen(@Param("taskId") Long taskId);

    @Select("SELECT COUNT(*) FROM coupon_task_fail WHERE task_id = #{taskId} AND status = 0 " +
            "AND user_id IS NOT NULL")
    int countOpenUsers(@Param("taskId") Long taskId);

    @Select("SELECT COUNT(*) FROM coupon_task_fail WHERE task_id = #{taskId} AND status = 1")
    int countResolved(@Param("taskId") Long taskId);

    @Select("SELECT * FROM coupon_task_fail WHERE task_id = #{taskId} AND status = 0 " +
            "AND user_id IS NOT NULL ORDER BY id LIMIT #{limit}")
    List<CouponTaskFail> findOpenUsers(@Param("taskId") Long taskId, @Param("limit") int limit);

    @Update("UPDATE coupon_task_fail SET status = 1, resolved_by_task_id = #{resolvedBy} " +
            "WHERE task_id = #{taskId} AND user_id = #{userId} AND status = 0")
    int resolve(@Param("taskId") Long taskId, @Param("userId") Long userId,
                @Param("resolvedBy") Long resolvedBy);

    @Update("<script>UPDATE coupon_task_fail SET status = 1, resolved_by_task_id = #{resolvedBy} " +
            "WHERE task_id = #{taskId} AND status = 0 AND user_id IN " +
            "<foreach collection='userIds' item='id' open='(' separator=',' close=')'>" +
            "#{id}</foreach></script>")
    int resolveBatch(@Param("taskId") Long taskId, @Param("userIds") List<Long> userIds,
                     @Param("resolvedBy") Long resolvedBy);

    @Insert("<script>" +
            "INSERT INTO coupon_task_fail (id, task_id, root_task_id, merchant_id, batch_no, " +
            "user_id, row_no, input_value, reason_code, reason, attempt_count, status) VALUES " +
            "<foreach collection='list' item='f' separator=','>" +
            "(#{f.id}, #{f.taskId}, #{f.rootTaskId}, #{f.merchantId}, #{f.batchNo}, " +
            "#{f.userId}, #{f.rowNo}, #{f.inputValue}, #{f.reasonCode}, #{f.reason}, " +
            "#{f.attemptCount}, #{f.status})" +
            "</foreach>" +
            " ON DUPLICATE KEY UPDATE attempt_count = attempt_count + 1, " +
            "reason_code = VALUES(reason_code), reason = VALUES(reason), " +
            "input_value = VALUES(input_value), updated_at = NOW()" +
            "</script>")
    int insertBatch(@Param("list") List<CouponTaskFail> list);

    /** 重新解析时先清掉上一轮的非法行，避免重复。 */
    @Update("DELETE FROM coupon_task_fail WHERE task_id = #{taskId} AND user_id IS NULL")
    int deleteInvalid(@Param("taskId") Long taskId);
}
