package com.locallife.merchant.notification;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商户站内通知。
 * <p>
 * 只写默认库，是支付/核销/退款/发券事件的<b>旁路</b>：写失败只记日志，不参与任何业务判定，
 * 也不影响主流程。{@code uk_ref(merchant_id, type, ref_type, ref_id)} 保证重复支付回调、
 * 重复事件不会重复通知。
 * <p>
 * 通知按商户维度共享：同店的店长和店员看到同一份列表，任一人标记已读即对全店生效。
 * 这是站内信而不是待办，不按员工区分。
 */
@Data
@TableName("merchant_notification")
public class MerchantNotification {

    /** 订单支付成功 */
    public static final String TYPE_ORDER_PAID = "ORDER_PAID";
    /** 用户申请退款 */
    public static final String TYPE_REFUND_APPLIED = "REFUND_APPLIED";
    /** 退款结算完成 */
    public static final String TYPE_REFUND_SETTLED = "REFUND_SETTLED";
    /** 运营人工处理完退款单 */
    public static final String TYPE_REFUND_MANUAL_DONE = "REFUND_MANUAL_DONE";
    /** 定向发券任务完成（全部成功或部分成功） */
    public static final String TYPE_COUPON_TASK_DONE = "COUPON_TASK_DONE";
    /** 定向发券任务失败 */
    public static final String TYPE_COUPON_TASK_FAILED = "COUPON_TASK_FAILED";
    /** 核销记录唯一键冲突（数据不一致） */
    public static final String TYPE_VERIFY_CONFLICT = "VERIFY_CONFLICT";

    public static final String REF_ORDER = "ORDER";
    public static final String REF_REFUND = "REFUND";
    public static final String REF_COUPON_TASK = "COUPON_TASK";
    public static final String REF_VERIFY = "VERIFY";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long merchantId;
    private String type;
    private String title;
    private String content;
    private String refType;
    private String refId;
    /** 已读时间；null 表示未读 */
    private LocalDateTime readAt;
    private LocalDateTime createdAt;
}
