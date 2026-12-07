package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.admin.support.AdminTicketRules;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 平台后台的售后工单处理：改状态 / 回复。
 * <p>
 * 查询（全量分页、详情、展示字段回填）在 {@link AdminAfterSaleQueryService}；这里只做写操作：
 * 写 {@code admin_id}、{@code status}、{@code admin_reply} 和 {@code updated_at}，
 * <b>不联动退款单、不群发站内信</b>。退款仍走原有退款/人工处理链路；
 * 工单是诉求记录，不是资金操作。
 * <p>
 * 处理完通过查询服务返回处理后的详情行，保证接口响应与列表/详情同一投影口径。
 */
@Service
@RequiredArgsConstructor
public class AdminAfterSaleService {

    private final AfterSaleTicketMapper ticketMapper;
    private final AdminAfterSaleQueryService queryService;

    /** 管理端工单行：用户昵称/商家名/处理人名由查询侧批量回填，缺失时为 null。 */
    public record AdminTicketRow(
            String ticketNo,
            Long userId,
            String userNickname,
            String orderNo,
            Long merchantId,
            String merchantName,
            String type,
            String reason,
            Integer status,
            Long adminId,
            String adminName,
            String adminReply,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /**
     * 处理工单：改状态和/或回复。字段为 null 表示不修改；两者都不传时参数错误。
     * <p>
     * {@code adminReply} 传空串视为清空回复（落库 NULL）；只要发生处理就记录
     * {@code admin_id = 当前管理员} 与 {@code updated_at}。
     *
     * @param adminId 当前管理员，由 Controller 从 {@code AdminContext} 取，不接受请求体传入
     */
    @Transactional
    public AdminTicketRow update(String ticketNo, Long adminId, Integer status, String adminReply) {
        String no = AdminTicketRules.requireTicketNo(ticketNo);
        if (status == null && adminReply == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "请提供要修改的内容");
        }
        AdminTicketRules.requireStatus(status);
        String reply = AdminTicketRules.normalizeReply(adminReply);

        if (ticketMapper.selectByTicketNo(no) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "工单不存在");
        }

        LambdaUpdateWrapper<AfterSaleTicket> patch = new LambdaUpdateWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getTicketNo, no)
                .set(AfterSaleTicket::getAdminId, adminId)
                .set(AfterSaleTicket::getUpdatedAt, LocalDateTime.now());
        if (status != null) {
            patch.set(AfterSaleTicket::getStatus, status);
        }
        if (adminReply != null) {
            // 显式 set(null)：MyBatis-Plus 的实体更新会忽略 null 字段，清空回复必须走 UpdateWrapper
            patch.set(AfterSaleTicket::getAdminReply, reply);
        }
        ticketMapper.update(null, patch);
        return queryService.detail(no);
    }
}
