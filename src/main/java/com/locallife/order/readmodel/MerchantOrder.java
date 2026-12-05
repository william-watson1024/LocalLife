package com.locallife.order.readmodel;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家订单/售后读模型：把按 user_id 分片的订单，按 merchant_id 再放一份。
 * <p>
 * 它是**派生数据**：权威仍然是 {@code orders}（订单状态）和 {@code payment_refund}（退款状态）。
 * 这里只用于商家端展示，永远不参与「能不能核销/能不能退款」的判定；丢了可以从订单和核销账本重建。
 * <p>
 * 主键就是订单号——一单一条，所以重复支付回调、重复核销、重复事件天然幂等（upsert 即可）。
 * {@code user_id} / 金额 / 下单时间允许为空：核销补偿只拿得到核销快照，商户展示也不需要用户 PII。
 */
@Data
@TableName("merchant_order")
public class MerchantOrder {
    @TableId(value = "order_no", type = IdType.INPUT)
    private String orderNo;
    private Long merchantId;
    private Long userId;
    private String productTitle;
    private Integer quantity;
    /** 多菜品明细 JSON，从订单复制；核销补偿行可为空，展示时回退摘要字段。 */
    @JsonIgnore
    private String itemsJson;
    private BigDecimal originalAmount;
    private BigDecimal discountAmount;
    private BigDecimal payAmount;
    private Integer orderStatus;
    private Integer refundStatus;
    private String refundReason;
    private LocalDateTime createdAt;
    private LocalDateTime paidAt;
    private LocalDateTime verifiedAt;
    private LocalDateTime refundedAt;
    private LocalDateTime syncedAt;
    private LocalDateTime updatedAt;
}
