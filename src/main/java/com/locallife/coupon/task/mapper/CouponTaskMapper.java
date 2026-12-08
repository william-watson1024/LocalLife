package com.locallife.coupon.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.coupon.task.CouponTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface CouponTaskMapper extends BaseMapper<CouponTask> {

    /** 同一模板只允许一个待执行/执行中的任务，避免库存和限领竞争。 */
    @Select("SELECT COUNT(*) FROM coupon_task WHERE template_id = #{templateId} " +
            "AND status IN (0, 1, 7)")
    int countActiveByTemplate(@Param("templateId") Long templateId);

    /** CAS 抢占执行权：重复消息只有一个消费者能把 PENDING 改成 RUNNING。 */
    @Update("UPDATE coupon_task SET status = 1, started_at = NOW(), error_message = NULL " +
            "WHERE id = #{id} AND status = 0")
    int markRunning(@Param("id") Long id);

    /** 只有 RUNNING 能落终态：看门狗置的 INTERRUPTED、外部取消的 CANCELLED 不被覆盖。 */
    @Update("UPDATE coupon_task SET status = #{status}, finished_at = NOW(), " +
            "success_count = #{success}, failed_count = #{failed}, read_row = #{readRow} " +
            "WHERE id = #{id} AND status = 1")
    int finish(@Param("id") Long id, @Param("status") int status,
               @Param("success") int success, @Param("failed") int failed,
               @Param("readRow") int readRow);

    /** 只有 RUNNING 能落终态，避免覆盖看门狗/取消写下的状态。 */
    @Update("UPDATE coupon_task SET status = #{status}, error_message = #{message}, " +
            "finished_at = NOW() WHERE id = #{id} AND status = 1")
    int fail(@Param("id") Long id, @Param("status") int status, @Param("message") String message);

    @Update("UPDATE coupon_task SET success_count = #{success}, failed_count = #{failed}, " +
            "read_row = #{readRow} WHERE id = #{id}")
    int updateProgress(@Param("id") Long id, @Param("success") int success,
                       @Param("failed") int failed, @Param("readRow") int readRow);

    /** 运行中只增不减；INTERRUPTED 后 reader 不能再把断点推回去。 */
    @Update("UPDATE coupon_task SET read_row = GREATEST(read_row, #{readRow}) " +
            "WHERE id = #{id} AND status = 1")
    int updateReadRow(@Param("id") Long id, @Param("readRow") int readRow);

    /** 中断时回退断点；只允许 RUNNING/INTERRUPTED，防止终态被改。 */
    @Update("UPDATE coupon_task SET read_row = #{readRow} " +
            "WHERE id = #{id} AND status IN (1, 2)")
    int setReadRow(@Param("id") Long id, @Param("readRow") int readRow);

    @Select("SELECT * FROM coupon_task WHERE status = 1 " +
            "AND updated_at < DATE_SUB(NOW(), INTERVAL #{minutes} MINUTE) " +
            "ORDER BY id LIMIT #{limit}")
    List<CouponTask> findStaleRunning(@Param("minutes") int minutes, @Param("limit") int limit);

    /** 解析线程随进程退出后，恢复卡在 PARSING 的任务。 */
    @Select("SELECT * FROM coupon_task WHERE status = 7 " +
            "AND updated_at < DATE_SUB(NOW(), INTERVAL #{minutes} MINUTE) " +
            "ORDER BY id LIMIT #{limit}")
    List<CouponTask> findStaleParsing(@Param("minutes") int minutes, @Param("limit") int limit);

    /** 解析出统计后先落库，库存不足/无有效用户时也能看到预计人数和非法行数。 */
    @Update("UPDATE coupon_task SET source_total_rows = #{totalRows}, " +
            "total_count = #{validUsers}, duplicate_rows = #{duplicateRows}, " +
            "invalid_rows = #{invalidRows} WHERE id = #{id} AND status = 7")
    int updateParsingStats(@Param("id") Long id, @Param("totalRows") int totalRows,
                           @Param("validUsers") int validUsers, @Param("duplicateRows") int duplicateRows,
                           @Param("invalidRows") int invalidRows);

    /** 解析成功：CAS 从 PARSING 进入 PENDING。 */
    @Update("UPDATE coupon_task SET status = 0, source_total_rows = #{totalRows}, " +
            "total_count = #{validUsers}, duplicate_rows = #{duplicateRows}, " +
            "invalid_rows = #{invalidRows}, error_message = NULL " +
            "WHERE id = #{id} AND status = 7")
    int finishParsing(@Param("id") Long id, @Param("totalRows") int totalRows,
                      @Param("validUsers") int validUsers, @Param("duplicateRows") int duplicateRows,
                      @Param("invalidRows") int invalidRows);

    /** 解析失败/解析后发现库存不足：CAS 从 PARSING 进入 FAILED。 */
    @Update("UPDATE coupon_task SET status = 5, error_message = #{message}, finished_at = NOW() " +
            "WHERE id = #{id} AND status = 7")
    int failParsing(@Param("id") Long id, @Param("message") String message);

    @Update("UPDATE coupon_task SET status = 2, error_message = #{message}, finished_at = NOW() " +
            "WHERE id = #{id} AND status = 1")
    int markInterrupted(@Param("id") Long id, @Param("message") String message);

    @Select("SELECT * FROM coupon_task WHERE id = #{id} FOR UPDATE")
    CouponTask selectForUpdate(@Param("id") Long id);

    @Select("SELECT * FROM coupon_task WHERE status = 0 " +
            "AND (scheduled_at IS NULL OR scheduled_at <= NOW()) " +
            "AND updated_at < DATE_SUB(NOW(), INTERVAL 60 SECOND) " +
            "ORDER BY id LIMIT #{limit}")
    List<CouponTask> findPendingToDispatch(@Param("limit") int limit);

    @Select("SELECT * FROM coupon_task WHERE root_task_id = #{rootTaskId} ORDER BY id")
    List<CouponTask> selectByRoot(@Param("rootTaskId") Long rootTaskId);
}
