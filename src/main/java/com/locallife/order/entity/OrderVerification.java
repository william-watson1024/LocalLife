package com.locallife.order.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 核销记录：一单一条。
 * <p>
 * {@code uk_order} 是核销幂等的最后一道锁。正常重复请求靠订单行锁 + 状态 60 提前返回，
 * 不会走到插入；真的撞了唯一键，说明数据已经不一致（比如订单是 20 但记录已存在），
 * 这种情况必须让事务回滚，不能当成功吞掉。
 * <p>
 * 展示字段（券码、套餐名、数量、实付、支付时间）是**核销时的快照**：今日核销只读本表，
 * 不再 join orders（两张分片表 join 会退化成 2048 条物理 SQL）；商品后来改名改价，
 * 历史记录也不跟着变。
 */
@Data
@TableName("order_verification")
public class OrderVerification {
    /** 分片表主键：雪花，64 张表各自自增会撞。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String orderNo;
    private Long merchantId;
    private Long staffId;
    private LocalDateTime verifiedAt;
    private String voucherCode;
    private String productTitle;
    private Integer quantity;
    private BigDecimal payAmount;
    private LocalDateTime paidAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
