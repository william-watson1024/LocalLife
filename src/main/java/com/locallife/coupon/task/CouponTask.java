package com.locallife.coupon.task;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商家定向发券任务。
 * <p>
 * 一个任务只处理一份 Excel 名单。重试/继续发放会新建任务，但共享 {@code rootTaskId}：
 * 幂等键是 {@code (rootTaskId, userId)}，所以跨任务也不会重复发同一个人。
 */
@Data
@TableName("coupon_task")
public class CouponTask {

    public static final int PENDING = 0;
    public static final int RUNNING = 1;
    public static final int INTERRUPTED = 2;
    public static final int SUCCESS = 3;
    public static final int PARTIAL_SUCCESS = 4;
    public static final int FAILED = 5;
    public static final int CANCELLED = 6;
    /** 上传后正在异步解析 Excel，尚未进入执行队列 */
    public static final int PARSING = 7;

    public static final String RETRY_FAILED = "FAILED_ONLY";
    public static final String RETRY_CONTINUE = "CONTINUE";
    public static final String RETRY_RESUME = "RESUME";

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;
    private String taskNo;
    /** 根任务；第一次创建时等于自身 id */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long rootTaskId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long parentTaskId;
    private Long merchantId;
    private Long templateId;
    private String title;
    /** EXCEL / FAIL_LIST */
    private String sourceType;
    /** 存储目录下的文件名，不存绝对路径 */
    private String sourceFile;
    private Integer sourceTotalRows;
    private Integer startRow;
    private String retryMode;
    private Integer resumeFromRow;
    private Integer resumeFromBatch;
    /** 0待执行 1执行中 2已中断 3成功 4部分成功 5失败 6已取消 */
    private Integer status;
    private Integer totalCount;
    /** 创建任务前模板已发数；0 表示本券首次发放 */
    private Integer templateIssuedBefore;
    private Integer successCount;
    private Integer failedCount;
    private Integer duplicateRows;
    private Integer invalidRows;
    /** 读取 checkpoint，只增不减；继续发放从这里往后 */
    private Integer readRow;
    private String errorMessage;
    private LocalDateTime scheduledAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private Long createdBy;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    public boolean terminal() {
        return status != null
                && (status == SUCCESS || status == PARTIAL_SUCCESS
                || status == FAILED || status == INTERRUPTED || status == CANCELLED);
    }

    public boolean canCancel() {
        return status != null
                && (status == PENDING || status == RUNNING || status == PARSING);
    }
}
