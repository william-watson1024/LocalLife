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

/** 定向发券失败记录；V2 建，V1 只记日志。 */
@Data
@TableName("coupon_task_fail")
public class CouponTaskFail {

    public static final int OPEN = 0;
    public static final int RESOLVED = 1;

    public static final String INVALID_USER_ID = "INVALID_USER_ID";
    public static final String USER_NOT_FOUND = "USER_NOT_FOUND";
    public static final String USER_DISABLED = "USER_DISABLED";
    public static final String LIMIT_REACHED = "LIMIT_REACHED";
    public static final String SOLD_OUT = "SOLD_OUT";
    public static final String TEMPLATE_OFF_SHELF = "TEMPLATE_OFF_SHELF";
    public static final String TASK_CANCELLED = "TASK_CANCELLED";
    public static final String SYSTEM_ERROR = "SYSTEM_ERROR";

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long taskId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long rootTaskId;
    private Long merchantId;
    private Integer batchNo;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long userId;
    private Integer rowNo;
    private String inputValue;
    private String reasonCode;
    private String reason;
    private Integer attemptCount;
    private Integer status;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long resolvedByTaskId;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
