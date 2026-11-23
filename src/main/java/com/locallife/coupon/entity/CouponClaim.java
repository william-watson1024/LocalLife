package com.locallife.coupon.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一次秒杀领取请求的最终结果。
 * <p>
 * 这张表不是券本身，而是「请求 — 结果」的账：同一个 claimId 不管被 RocketMQ 重投多少次，
 * 只会存在一行。consumer 在扣库存、插 user_coupon 的同一个事务里写它，
 * 重复消息先在 {@code uk_claim_id} 上被挡住，从根上避免重复处理。
 */
@Data
@TableName("coupon_claim")
public class CouponClaim {

    public static final int SUCCESS = 1;
    public static final int FAILED = 2;

    /** 分片表主键：雪花，64 张表各自自增会撞。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 客户端 requestId，全局唯一，是消息幂等键 */
    private String claimId;
    /** 本次发券对应的 Redis 预扣 id；缓存缺失后的重复预扣各不相同 */
    private String attemptId;
    private Long userId;
    private Long templateId;
    private Long userCouponId;
    /** 该用户对这张券的第几次领取，成功时由 DB 计数得出 */
    private Integer claimCount;
    /** 1 成功 2 失败；没有 0，DB 里只落最终态 */
    private Integer status;
    /** SOLD_OUT / ENDED / OFF_SHELF / LIMIT_REACHED / TIMEOUT */
    private String failReason;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
