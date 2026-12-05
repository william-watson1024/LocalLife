package com.locallife.order.readmodel;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端全状态订单索引：把按 user_id 分片的订单，按 order_no 再放一份到默认库。
 * <p>
 * 它是**派生数据**：权威仍然是 {@code orders}（订单状态）和 {@code payment_refund}（退款状态）。
 * 与 {@link MerchantOrder} 的区别是覆盖范围：这里连待支付（10）、已取消（30）、已超时（40）
 * 的订单也有行，管理端因此能看到全状态订单；商家读模型只记录已支付之后的订单。
 * <p>
 * 主键就是订单号——一单一条，所有写入都按 order_no upsert，重复事件天然幂等。
 * 本表只用于管理端展示，永远不参与「能不能支付/核销/退款」的判定；丢了可以从订单账本重建。
 * {@code user_id} 允许为空：历史订单或核销补偿只拿得到单号时，后续事件会补上。
 */
@Data
@TableName("admin_order_index")
public class AdminOrderIndex {

    @TableId(value = "order_no", type = IdType.INPUT)
    private String orderNo;
    private Long userId;
    private Long merchantId;
    private String productTitle;
    private Integer quantity;
    private BigDecimal payAmount;
    /** 10待支付 20已支付 30已取消 40已超时 50异常 60已核销 70退款中 80已退款 */
    private Integer orderStatus;
    /** 0待退款 1已退款 2退款失败 3退款中 4需人工 5已人工处理 */
    private Integer refundStatus;
    private String refundReason;
    /** 多菜品明细 JSON，从订单复制；旧行可为空，展示时回退摘要字段。 */
    @JsonIgnore
    private String itemsJson;
    private LocalDateTime createdAt;
    private LocalDateTime paidAt;
    private LocalDateTime verifiedAt;
    /** 取消/超时关单时间；已支付之后的订单为空。 */
    private LocalDateTime closedAt;
    private LocalDateTime refundedAt;
    private LocalDateTime updatedAt;
}
