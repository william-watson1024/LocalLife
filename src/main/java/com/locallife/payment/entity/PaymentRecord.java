package com.locallife.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("payment_record")
public class PaymentRecord {

    /** 入账成功 */
    public static final int STATUS_OK = 1;
    /** 金额对不上等异常：不改订单，等人工核对 */
    public static final int STATUS_ABNORMAL = 9;

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private String channel;
    private String channelTradeNo;
    private BigDecimal amount;
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
