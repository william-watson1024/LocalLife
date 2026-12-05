package com.locallife.settlement.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商家结算账单：把一个商家在一个核销日内的已核销订单归集成一条。
 * <p>
 * 只是**记账**，不接真实分账/打款：{@code status} 由平台后台人工从「待打款」标记为「已打款」，
 * 不触发任何资金划转。权威数据是 {@code merchant_verification}（已核销读模型），
 * 本表是按结算日归集出来的快照。
 * <p>
 * 唯一键是 {@code (merchant_id, period_date)}：重跑定时任务或手动补账时，已存在的账单
 * （尤其是已打款的）一律跳过，不覆盖。补历史账只能重新按日生成，不会改已有行。
 */
@Data
@TableName("merchant_settlement")
public class MerchantSettlement {

    /** 待打款：账单已生成，平台尚未确认打款 */
    public static final int STATUS_UNPAID = 0;
    /** 已打款：平台线下打款后人工标记；只记录状态和时间，不发起资金划转 */
    public static final int STATUS_PAID = 1;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long merchantId;
    /** 结算日：按 merchant_verification.verified_at 的日期归集 */
    private LocalDate periodDate;
    private Integer orderCount;
    private BigDecimal grossAmount;
    private BigDecimal commissionRate;
    private BigDecimal commissionAmount;
    private BigDecimal netAmount;
    private Integer status;
    private LocalDateTime paidAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
