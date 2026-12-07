package com.locallife.order.aftersale;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.locallife.common.payment.RefundReasons;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 用户售后原因：只存用户在退款申请弹窗里填写的内容。
 * <p>
 * 退款能不能退、退到哪一步，权威仍然是 {@code payment_refund}；这张表不参与任何状态判定，
 * 只是把「为什么退」记下来，供订单详情和客服查看。因此它放在默认库（不分片），
 * 不给 {@code payment_refund} 加列，也不用改 64 张分片表。
 * <p>
 * {@code order_no} 唯一：一单一条。重复提交/重复事件按
 * {@code INSERT ... ON DUPLICATE KEY UPDATE} 覆盖原因，不会产生第二行。
 */
@Data
@TableName("order_after_sale")
public class OrderAfterSale {

    public static final String REASON_NOT_WANT = RefundReasons.NOT_WANT;
    public static final String REASON_PLAN_CHANGED = RefundReasons.PLAN_CHANGED;
    public static final String REASON_WRONG_PURCHASE = RefundReasons.WRONG_PURCHASE;
    public static final String REASON_OTHER = RefundReasons.OTHER;

    /** 对外契约只接受这四个枚举。 */
    public static final Set<String> REASON_CODES = RefundReasons.CODES;

    /** 旧调用（不带 body）没有原因可填，落到「其他」而不是留空。 */
    public static final String DEFAULT_REASON_CODE = RefundReasons.DEFAULT;

    /** 补充说明上限，和接口校验、前端 maxlength 保持一致。 */
    public static final int MAX_REASON_TEXT = RefundReasons.MAX_TEXT;

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long merchantId;
    /** 对应 payment_refund.id；退款申请成功后回填 */
    private Long refundId;
    private String reasonCode;
    private String reasonText;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
