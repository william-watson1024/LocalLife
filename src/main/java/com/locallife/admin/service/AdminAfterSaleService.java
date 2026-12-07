package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 平台后台的售后工单管理：全量查询、详情、处理（改状态/回复）。
 * <p>
 * 工单在默认库 {@code ds_default}，平台可以按状态和关键词跨用户检索；用户昵称、商家名、
 * 处理人名都按当前页的 id 批量回填，不按行查库。目标被删/缺名字时字段返回 null，
 * 管理端看到真实数据，不套「匿名用户」这类展示兜底。
 * <p>
 * 处理只改工单本身：写 {@code admin_id}、{@code status}、{@code admin_reply} 和
 * {@code updated_at}，<b>不联动退款单、不群发站内信</b>。退款仍走原有退款/人工处理链路；
 * 工单是诉求记录，不是资金操作。
 */
@Service
@RequiredArgsConstructor
public class AdminAfterSaleService {

    private static final int KEYWORD_MAX_LENGTH = 64;

    private final AfterSaleTicketMapper ticketMapper;
    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final AdminUserMapper adminUserMapper;

    /** 管理端工单行：用户昵称/商家名/处理人名由 Service 批量回填，缺失时为 null。 */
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
     * 工单分页：status 0/1/2/3（空为全部），keyword 模糊匹配 ticketNo / orderNo / reason。
     * 排序 created_at DESC、id DESC，同一秒用 id 兜底，翻页不重不漏。
     */
    public PageResult<AdminTicketRow> list(Integer status, String keyword, PageQuery query) {
        requireStatus(status);
        String kw = plainKeyword(keyword);

        LambdaQueryWrapper<AfterSaleTicket> wrapper = new LambdaQueryWrapper<AfterSaleTicket>()
                .eq(status != null, AfterSaleTicket::getStatus, status);
        if (kw != null) {
            wrapper.and(w -> w.like(AfterSaleTicket::getTicketNo, kw)
                    .or().like(AfterSaleTicket::getOrderNo, kw)
                    .or().like(AfterSaleTicket::getReason, kw));
        }
        wrapper.orderByDesc(AfterSaleTicket::getCreatedAt)
                .orderByDesc(AfterSaleTicket::getId);

        Page<AfterSaleTicket> page = ticketMapper.selectPage(query.toPage(), wrapper);
        Page<AdminTicketRow> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(toRows(page.getRecords()));
        return PageResult.of(out);
    }

    /** 工单详情；不存在 404「工单不存在」。 */
    public AdminTicketRow detail(String ticketNo) {
        AfterSaleTicket ticket = requireTicket(ticketNo);
        return toRows(List.of(ticket)).get(0);
    }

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
        String no = requireTicketNo(ticketNo);
        if (status == null && adminReply == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "请提供要修改的内容");
        }
        requireStatus(status);
        String reply = normalizeReply(adminReply);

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
        return detail(no);
    }

    private List<AdminTicketRow> toRows(List<AfterSaleTicket> tickets) {
        if (tickets == null || tickets.isEmpty()) {
            return List.of();
        }
        Map<Long, String> nicknames = userNicknames(tickets);
        Map<Long, String> merchantNames = merchantNames(tickets);
        Map<Long, String> adminNames = adminNames(tickets);
        return tickets.stream()
                .map(t -> new AdminTicketRow(
                        t.getTicketNo(),
                        t.getUserId(),
                        nicknames.get(t.getUserId()),
                        t.getOrderNo(),
                        t.getMerchantId(),
                        merchantNames.get(t.getMerchantId()),
                        t.getType(),
                        t.getReason(),
                        t.getStatus(),
                        t.getAdminId(),
                        t.getAdminId() == null ? null : adminNames.get(t.getAdminId()),
                        t.getAdminReply(),
                        t.getCreatedAt(),
                        t.getUpdatedAt()))
                .toList();
    }

    private Map<Long, String> userNicknames(List<AfterSaleTicket> rows) {
        Set<Long> ids = ids(rows.stream().map(AfterSaleTicket::getUserId).toList());
        return ids.isEmpty() ? Map.of()
                : namesByIds(userMapper.selectByIds(ids), User::getId, User::getNickname);
    }

    private Map<Long, String> merchantNames(List<AfterSaleTicket> rows) {
        Set<Long> ids = ids(rows.stream().map(AfterSaleTicket::getMerchantId).toList());
        return ids.isEmpty() ? Map.of()
                : namesByIds(merchantMapper.selectByIds(ids), Merchant::getId, Merchant::getName);
    }

    private Map<Long, String> adminNames(List<AfterSaleTicket> rows) {
        Set<Long> ids = ids(rows.stream().map(AfterSaleTicket::getAdminId).toList());
        return ids.isEmpty() ? Map.of()
                : namesByIds(adminUserMapper.selectByIds(ids), AdminUser::getId, AdminUser::getName);
    }

    /**
     * 批量取「id → 名字」：没名字的行直接丢掉，回填前统一去首尾空白；
     * 目标被删或名字为空时不出现在结果里，行上对应字段保持 null。
     */
    private static <T> Map<Long, String> namesByIds(List<T> loaded,
                                                    Function<T, Long> idOf,
                                                    Function<T, String> nameOf) {
        return loaded.stream()
                .filter(item -> StringUtils.hasText(nameOf.apply(item)))
                .collect(Collectors.toMap(idOf, item -> nameOf.apply(item).trim(), (a, b) -> a));
    }

    private static Set<Long> ids(List<Long> values) {
        return values.stream().filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private AfterSaleTicket requireTicket(String ticketNo) {
        AfterSaleTicket ticket = ticketMapper.selectByTicketNo(requireTicketNo(ticketNo));
        if (ticket == null) {
            throw new BizException(ResultCode.NOT_FOUND, "工单不存在");
        }
        return ticket;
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

    private static void requireStatus(Integer status) {
        if (status != null && !AfterSaleTicket.STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "工单状态不正确");
        }
    }

    /** 回复去首尾空白：null 表示不修改；空白串表示清空（落库 null）。 */
    private static String normalizeReply(String adminReply) {
        if (adminReply == null) {
            return null;
        }
        String text = adminReply.trim();
        if (text.length() > AfterSaleTicket.MAX_REPLY_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "回复内容最多 " + AfterSaleTicket.MAX_REPLY_LENGTH + " 字");
        }
        return text.isEmpty() ? null : text;
    }

    private static String plainKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
