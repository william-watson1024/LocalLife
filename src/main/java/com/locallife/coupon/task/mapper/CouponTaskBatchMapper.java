package com.locallife.coupon.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.task.CouponTaskBatch;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface CouponTaskBatchMapper extends BaseMapper<CouponTaskBatch> {

    @Select("SELECT * FROM coupon_task_batch WHERE task_id = #{taskId} AND batch_no = #{batchNo}")
    CouponTaskBatch selectByTaskBatch(@Param("taskId") Long taskId, @Param("batchNo") int batchNo);

    @Select("SELECT COALESCE(SUM(success_count), 0) FROM coupon_task_batch WHERE task_id = #{taskId}")
    int sumSuccess(@Param("taskId") Long taskId);

    @Select("SELECT COUNT(*) FROM coupon_task_batch WHERE task_id = #{taskId} AND status IN (0, 1)")
    int countUnfinished(@Param("taskId") Long taskId);

    @Select("SELECT COALESCE(MAX(batch_no), 0) FROM coupon_task_batch WHERE task_id = #{taskId}")
    int maxBatchNo(@Param("taskId") Long taskId);

    @Select("SELECT * FROM coupon_task_batch WHERE task_id = #{taskId} " +
            "AND status IN (0, 1) ORDER BY batch_no")
    List<CouponTaskBatch> selectPendingList(@Param("taskId") Long taskId);

    /** 继续发放的兜底起点：最早一个未 DONE 的批次。 */
    @Select("SELECT MIN(from_row) FROM coupon_task_batch " +
            "WHERE task_id = #{taskId} AND status IN (0, 1, 4)")
    Integer minUnfinishedFromRow(@Param("taskId") Long taskId);
}
