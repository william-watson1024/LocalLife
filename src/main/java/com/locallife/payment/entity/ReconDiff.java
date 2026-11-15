package com.locallife.payment.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 对账差异。只记录，不自动修——自动补单会改订单状态和库存，先让人看一眼。
 */
@Data
@TableName("recon_diff")
public class ReconDiff {

    /** 渠道有、本地没有：用户付了钱但我们没记账 */
    public static final String CHANNEL_ONLY = "CHANNEL_ONLY";
    /** 本地有、渠道没有：我们记了钱，渠道说没这笔 */
    public static final String LOCAL_ONLY = "LOCAL_ONLY";
    /** 两边都有，金额不等 */
    public static final String AMOUNT_MISMATCH = "AMOUNT_MISMATCH";
    /** 两边都有，渠道说交易已关闭/撤销 */
    public static final String STATUS_MISMATCH = "STATUS_MISMATCH";

    public static final int WAIT = 0;
    public static final int HANDLED = 1;
    public static final int IGNORED = 2;

    @TableId(type = IdType.AUTO)
    private Long id;
    private LocalDate billDate;
    private String channel;
    private String orderNo;
    private String channelTradeNo;
    private String type;
    private BigDecimal localAmount;
    private BigDecimal channelAmount;
    private String detail;
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
