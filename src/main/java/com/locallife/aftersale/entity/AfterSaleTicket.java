package com.locallife.aftersale.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 售后工单：用户就某笔订单提交的售后问题，由平台管理端处理/回复/关闭。
 * <p>
 * 和退款单（{@code payment_refund}）是两件事：退款单在分片库、负责资金流转；
 * 工单只记录用户诉求与平台处理过程，不参与「能不能退」的判定。
 * <p>
 * 表在默认库 {@code ds_default}（不分片）。订单按 {@code user_id} 分片，而平台要按状态/关键词
 * 跨用户查全量工单，因此工单不跟着 {@code orders} 分片；{@code merchant_id} 是提交时的订单快照，
 * 管理端列表直接用它回填商家名，无需回表分片库。
 * <p>
 * 同一 {@code order_no} 允许存在多条历史工单（解决/关闭后可再次提交），但同一时间只允许
 * 一条 {@link #STATUS_PENDING} / {@link #STATUS_PROCESSING} 的工单，重复提交由 Service 校验拦截。
 */
@Data
@TableName("after_sale_ticket")
public class AfterSaleTicket {

    /** 退款相关诉求。 */
    public static final String TYPE_REFUND = "REFUND";
    /** 其他售后问题。 */
    public static final String TYPE_OTHER = "OTHER";
    /** 对外契约只接受这两个枚举。 */
    public static final Set<String> TYPES = Set.of(TYPE_REFUND, TYPE_OTHER);

    /** 待处理：用户刚提交，管理端还未接手。 */
    public static final int STATUS_PENDING = 0;
    /** 处理中：管理端已接手。 */
    public static final int STATUS_PROCESSING = 1;
    /** 已解决。 */
    public static final int STATUS_RESOLVED = 2;
    /** 已关闭：用户撤回或平台关闭，不再处理。 */
    public static final int STATUS_CLOSED = 3;
    /** 全部合法状态。 */
    public static final Set<Integer> STATUSES = Set.of(
            STATUS_PENDING, STATUS_PROCESSING, STATUS_RESOLVED, STATUS_CLOSED);
    /** 处理中的状态：同一订单在这两个状态下不允许重复提交。 */
    public static final Set<Integer> ACTIVE_STATUSES = Set.of(STATUS_PENDING, STATUS_PROCESSING);

    /** 与 {@code reason VARCHAR(500)} 对齐。 */
    public static final int MAX_REASON_LENGTH = 500;
    /** 与 {@code admin_reply VARCHAR(1000)} 对齐。 */
    public static final int MAX_REPLY_LENGTH = 1000;
    /** 与 {@code ticket_no VARCHAR(32)} 对齐。 */
    public static final int MAX_NO_LENGTH = 32;

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 工单号：T + yyyyMMddHHmmss + 4 位随机数，见 TicketNoGenerator。 */
    private String ticketNo;
    private Long userId;
    private String orderNo;
    /** 订单提交时的商家，管理端列表直接回填商家名。 */
    private Long merchantId;
    /** REFUND / OTHER。 */
    private String type;
    /** 用户填写的问题描述。 */
    private String reason;
    /** 0 待处理 / 1 处理中 / 2 已解决 / 3 已关闭。 */
    private Integer status;
    /** 最近一次处理的管理员 admin_user.id；未处理时为空。 */
    private Long adminId;
    /** 管理端回复，可为空。 */
    private String adminReply;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
