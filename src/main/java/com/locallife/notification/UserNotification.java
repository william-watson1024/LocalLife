package com.locallife.notification;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * C 端用户站内通知。
 * <p>
 * 只写默认库，是支付/核销/退款/发券事件的<b>旁路</b>：写失败只记日志，不参与任何业务判定，
 * 也不影响主流程。{@code uk_ref(user_id, type, ref_type, ref_id)} 保证重复支付回调、
 * 重复退款结算、重复发券不会重复通知。
 * <p>
 * 和商户通知的区别：通知按<b>用户</b>维度独立，同一个人在一台设备上标记已读即全部生效；
 * 不做短信/推送，只做站内信。
 */
@Data
@TableName("user_notification")
public class UserNotification {

    /** 优惠券到账（普通领取 / 秒杀 / 定向发券） */
    public static final String TYPE_COUPON_RECEIVED = "COUPON_RECEIVED";
    /** 订单支付成功 */
    public static final String TYPE_ORDER_PAID = "ORDER_PAID";
    /** 订单核销成功 */
    public static final String TYPE_ORDER_VERIFIED = "ORDER_VERIFIED";
    /** 用户退款申请已提交 */
    public static final String TYPE_REFUND_APPLIED = "REFUND_APPLIED";
    /** 退款结算完成 */
    public static final String TYPE_REFUND_SETTLED = "REFUND_SETTLED";

    public static final String REF_COUPON = "COUPON";
    public static final String REF_ORDER = "ORDER";
    public static final String REF_REFUND = "REFUND";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String type;
    private String title;
    private String content;
    private String refType;
    private String refId;
    /** 已读时间；null 表示未读 */
    private LocalDateTime readAt;
    private LocalDateTime createdAt;
}
