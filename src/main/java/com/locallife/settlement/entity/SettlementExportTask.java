package com.locallife.settlement.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 结算导出异步任务。
 * <p>
 * 状态机：{@link #STATUS_PENDING} → {@link #STATUS_RUNNING} → {@link #STATUS_DONE} /
 * {@link #STATUS_FAILED}。领取（0 → 1）以及完成/失败（1 → 2 / 1 → 3）都是带前置状态的
 * 条件 UPDATE：多实例并发时只有一个能把同一条任务推进到「处理中」，不会重复导出。
 * <p>
 * 过滤条件在创建时固化，口径与 {@code GET /api/admin/settlements} 列表一致：
 * {@code merchant_id}、{@code status_filter}（0 待打款 / 1 已打款）、{@code period_date}（结算日），
 * 三者都可为空表示不过滤。{@code file_path} 只在服务端使用，接口不返回。
 */
@Data
@TableName("settlement_export_task")
public class SettlementExportTask {

    /** 待处理：已创建，等 worker 领取 */
    public static final int STATUS_PENDING = 0;
    /** 处理中：已被某个实例领取，正在查库/写文件 */
    public static final int STATUS_RUNNING = 1;
    /** 完成：文件已生成，可以下载 */
    public static final int STATUS_DONE = 2;
    /** 失败：error_message 记录原因，不自动重试 */
    public static final int STATUS_FAILED = 3;

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 任务号：SE + 雪花 id，长度 21，全局唯一 */
    private String taskNo;
    /** 创建人 admin_user.id；任务列表按它做「只看自己的」 */
    private Long adminId;
    /** 过滤：商家 id，NULL 表示全部商家 */
    private Long merchantId;
    /** 过滤：账单状态 0 待打款 / 1 已打款，NULL 表示全部（列名 status_filter，避免和任务状态 status 混淆） */
    private Integer statusFilter;
    /** 过滤：结算日，NULL 表示全部日期 */
    private LocalDate periodDate;
    /** 任务状态，见 STATUS_* 常量 */
    private Integer status;
    /** 下载时展示的文件名：结算账单-yyyyMMddHHmmss-{taskNo}.xlsx */
    private String fileName;
    /** 服务端绝对路径，仅下载时回读，不对外返回 */
    private String filePath;
    /** 导出行数，成功后写入 */
    private Integer rowCount;
    /** 失败原因，应用层截断 500 */
    private String errorMessage;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
    /** 完成/失败时间 */
    private LocalDateTime finishedAt;
}
