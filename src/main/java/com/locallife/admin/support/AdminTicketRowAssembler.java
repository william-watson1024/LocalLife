package com.locallife.admin.support;

import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.admin.service.AdminAfterSaleService.AdminTicketRow;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端工单行的装配：把工单实体批量回填成展示行。
 * <p>
 * 用户昵称、商家名、处理人名都按当前页的 id 批量查一次，不逐行回表；目标被删或没有名字时
 * 字段保持 null，管理端看到真实数据，不套「匿名用户」这类展示兜底。
 * <p>
 * 只负责「实体 → 行」的投影，不碰工单的筛选条件与状态机；列表/详情查询在
 * {@code AdminAfterSaleQueryService}，工单处理在 {@code AdminAfterSaleService}。
 */
@Component
@RequiredArgsConstructor
public class AdminTicketRowAssembler {

    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final AdminUserMapper adminUserMapper;

    /** 当页工单 → 管理端行；空列表直接返回，不发名字查询。 */
    public List<AdminTicketRow> assemble(List<AfterSaleTicket> tickets) {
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
}
