package com.locallife.order.readmodel;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家核销读模型：同一笔核销按 merchant_id 再放一份，供商家端查询。
 * <p>
 * 它是**派生数据**：权威仍然是 {@code order_verification}（账本）和 {@code orders}（状态）。
 * 这里只用于展示，永远不参与"能不能核销/能不能退款"的判定；丢了可以从账本重建。
 * <p>
 * 主键就是订单号——一单一条核销，所以重复同步天然幂等（upsert 即可）。
 */
@Data
@TableName("merchant_verification")
public class MerchantVerification {
    @TableId(value = "order_no", type = IdType.INPUT)
    private String orderNo;
    private Long merchantId;
    private Long staffId;
    private LocalDateTime verifiedAt;
    private String voucherCode;
    private String productTitle;
    private Integer quantity;
    private BigDecimal payAmount;
    private LocalDateTime paidAt;
    private LocalDateTime syncedAt;
}
