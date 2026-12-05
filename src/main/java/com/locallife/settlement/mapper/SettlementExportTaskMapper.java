package com.locallife.settlement.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.settlement.entity.SettlementExportTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 结算导出任务的存取。表在 {@code ds_default}（不分片），读写都是单表查询。
 * <p>
 * 状态推进一律用带前置状态的条件 UPDATE：领取是 {@code 0 → 1}，完成是 {@code 1 → 2}，
 * 失败是 {@code 1 → 3}。受影响行为 0 就说明任务已被别的实例/别的状态推进过，调用方不再继续。
 */
@Mapper
public interface SettlementExportTaskMapper extends BaseMapper<SettlementExportTask> {

    /** 最老的一条待处理任务；worker 每轮只领一条，避免把连接池占满。 */
    @Select("SELECT * FROM settlement_export_task WHERE status = 0 ORDER BY id LIMIT 1")
    SettlementExportTask selectNextPending();

    /**
     * 条件领取：只有 status 还是 0 才能改成 1。
     *
     * @return 1 表示领取成功；0 表示已被别的实例抢走
     */
    @Update("UPDATE settlement_export_task SET status = 1, updated_at = #{now} " +
            "WHERE id = #{id} AND status = 0")
    int claim(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 启动补偿：把长时间停在「处理中」的任务放回「待处理」。
     * 只动 {@code updated_at < before} 的行，避免抢走另一个实例正在正常执行的任务。
     *
     * @return 被重置的任务数
     */
    @Update("UPDATE settlement_export_task SET status = 0, updated_at = #{now} " +
            "WHERE status = 1 AND updated_at < #{before}")
    int resetStaleRunning(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);
}
