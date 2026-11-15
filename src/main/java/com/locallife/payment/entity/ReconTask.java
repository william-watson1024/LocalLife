package com.locallife.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 一次对账的摘要：回答「昨天对账跑了没有、差了几笔」。
 * <p>
 * {@code (bill_date, channel)} 唯一，顺便当并发锁用：两个实例同时跑，只有一个插得进去。
 */
@Data
@TableName("recon_task")
public class ReconTask {

    public static final int RUNNING = 0;
    public static final int SUCCESS = 1;
    public static final int FAILED = 2;

    @TableId(type = IdType.AUTO)
    private Long id;
    private LocalDate billDate;
    private String channel;
    private Integer channelCount;
    private Integer localCount;
    private Integer diffCount;
    private Integer status;
    private String message;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
