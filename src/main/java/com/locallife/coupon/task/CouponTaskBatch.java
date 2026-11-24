package com.locallife.coupon.task;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 批次台账：预扣、成功、回退都记在这里，崩溃后靠它恢复。 */
@Data
@TableName("coupon_task_batch")
public class CouponTaskBatch {

    public static final int PENDING = 0;
    public static final int PROCESSING = 1;
    public static final int DONE = 2;
    public static final int FAILED = 3;
    /** 任务中断时放弃：库存已结算，读取断点会回退重读 */
    public static final int ABANDONED = 4;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long taskId;
    private Integer batchNo;
    private Integer fromRow;
    private Integer toRow;
    private Integer userCount;
    /** 处理前同 root 已发人数；重试时用于区分“这次新发”和“原来就有” */
    private Integer existingCount;
    private Integer reservedCount;
    private Integer successCount;
    private Integer releasedCount;
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
