package com.locallife.aftersale.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.aftersale.support.TicketNoGenerator;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 用户侧售后工单：提交、本人列表、本人详情。
 * <p>
 * 订单归属校验只认 {@code (user_id, order_no)}：订单不存在与不是本人的统一 404，
 * 不区分两种失败原因，避免拿单号试探别人订单。工单落默认库，订单只读分片库，
 * 两者不是同一个事务；工单写入失败不会影响订单。
 * <p>
 * 同一个订单在 {@code status} 0/1 时只允许一条工单：提交前先锁住订单行，再按 order_no
 * 检查处理中的工单。并发提交同一订单的请求会在订单行上串行，第二个请求看到第一条后返回
 * BIZ_ERROR；工单表本身没有部分唯一索引，锁订单行是当前成本最低的串行化手段。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AfterSaleTicketService {

    private final AfterSaleTicketMapper ticketMapper;
    private final OrderMapper orderMapper;
    private final TicketNoGenerator ticketNoGenerator;

    /** 用户可见的工单字段：不返回 id / userId / merchantId / adminId 等内部字段。 */
    public record TicketView(
            String ticketNo,
            String orderNo,
            String type,
            String reason,
            Integer status,
            String adminReply,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /**
     * 提交售后工单。
     * <p>
     * 校验顺序：订单号/类型/原因 → 订单归属 → 是否已有处理中工单 → 落库。
     * 订单状态不做限制：已支付、核销、退款中的订单都可以发起售后咨询；能不能退款仍由退款链路判断。
     * 返回落库后的工单行（含 ticketNo 与时间），前端可直接展示。
     */
    @Transactional
    public TicketView create(Long userId, String orderNo, String type, String reason) {
        String no = requireOrderNo(orderNo);
        String ticketType = requireType(type);
        String text = requireReason(reason);

        // 锁住订单行：同一订单的并发提交在这里串行，避免两个请求都通过「无处理中工单」检查。
        // 与退款链路使用同一把订单行锁，且锁顺序都是「先订单行、后业务行」，不会形成环。
        Order order = orderMapper.selectByOrderNoForUpdate(userId, no);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        if (ticketMapper.countActiveByOrderNo(no) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该订单已有处理中的售后工单");
        }

        AfterSaleTicket ticket = new AfterSaleTicket();
        ticket.setUserId(userId);
        ticket.setOrderNo(no);
        ticket.setMerchantId(order.getMerchantId());
        ticket.setType(ticketType);
        ticket.setReason(text);
        // 显式写 0，不依赖 DDL 默认值
        ticket.setStatus(AfterSaleTicket.STATUS_PENDING);

        // ticket_no 是唯一键：撞号时换一个号重试，不把「随机数重复」暴露成 500
        for (int attempt = 0; attempt < 3; attempt++) {
            ticket.setTicketNo(ticketNoGenerator.next());
            try {
                ticketMapper.insert(ticket);
                return toView(ticket);
            } catch (DuplicateKeyException e) {
                log.warn("[售后工单] 工单号冲突，换号重试 ticketNo={} attempt={}",
                        ticket.getTicketNo(), attempt + 1);
            }
        }
        throw new BizException(ResultCode.BIZ_ERROR, "工单提交失败，请稍后重试");
    }

    /**
     * 本人工单分页，按 created_at DESC、id DESC：同一秒创建的两条靠 id 兜底，
     * 翻页不重不漏。空页返回 total=0，不报错。
     */
    public PageResult<TicketView> list(Long userId, PageQuery query) {
        Page<AfterSaleTicket> page = ticketMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<AfterSaleTicket>()
                        .eq(AfterSaleTicket::getUserId, userId)
                        .orderByDesc(AfterSaleTicket::getCreatedAt)
                        .orderByDesc(AfterSaleTicket::getId));

        Page<TicketView> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream().map(AfterSaleTicketService::toView).toList());
        return PageResult.of(out);
    }

    /** 本人工单详情：不存在或不是本人的统一 404「工单不存在」。 */
    public TicketView detail(Long userId, String ticketNo) {
        String no = requireTicketNo(ticketNo);
        AfterSaleTicket ticket = ticketMapper.selectByTicketNoAndUser(no, userId);
        if (ticket == null) {
            throw new BizException(ResultCode.NOT_FOUND, "工单不存在");
        }
        return toView(ticket);
    }

    private static TicketView toView(AfterSaleTicket ticket) {
        return new TicketView(
                ticket.getTicketNo(),
                ticket.getOrderNo(),
                ticket.getType(),
                ticket.getReason(),
                ticket.getStatus(),
                ticket.getAdminReply(),
                ticket.getCreatedAt(),
                ticket.getUpdatedAt());
    }

    private static String requireOrderNo(String orderNo) {
        if (!StringUtils.hasText(orderNo)) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少订单号");
        }
        String no = orderNo.trim();
        if (no.length() > AfterSaleTicket.MAX_NO_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单号不正确");
        }
        return no;
    }

    private static String requireTicketNo(String ticketNo) {
        if (!StringUtils.hasText(ticketNo)) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少工单号");
        }
        String no = ticketNo.trim();
        if (no.length() > AfterSaleTicket.MAX_NO_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "工单号不正确");
        }
        return no;
    }

    /** 只接受 REFUND / OTHER，大小写敏感；不做静默转大写，避免前端传错还「成功」。 */
    private static String requireType(String type) {
        if (!StringUtils.hasText(type)) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择售后类型");
        }
        String value = type.trim();
        if (!AfterSaleTicket.TYPES.contains(value)) {
            throw new BizException(ResultCode.PARAM_ERROR, "售后类型不正确");
        }
        return value;
    }

    /** 原因去首尾空白后 1-500 字；只含空白视为没填。 */
    private static String requireReason(String reason) {
        if (!StringUtils.hasText(reason)) {
            throw new BizException(ResultCode.PARAM_ERROR, "请填写售后原因");
        }
        String text = reason.trim();
        if (text.length() > AfterSaleTicket.MAX_REASON_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "售后原因最多 " + AfterSaleTicket.MAX_REASON_LENGTH + " 字");
        }
        return text;
    }
}
