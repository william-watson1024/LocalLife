package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.support.AdminTicketRowAssembler;
import com.locallife.admin.support.AdminTicketRules;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.aftersale.mapper.AfterSaleTicketMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 平台后台的售后工单查询（只读）：全量分页与详情。
 * <p>
 * 工单在默认库 {@code ds_default}，平台可以按状态和关键词跨用户检索；用户昵称、商家名、
 * 处理人名由 {@link AdminTicketRowAssembler} 按当前页的 id 批量回填，不按行查库。
 * <p>
 * 写操作（改状态/回复）不在这里，见 {@code AdminAfterSaleService}：查询与处理拆开，
 * 查询侧只依赖工单表和展示用回填，不引入更新语句。
 */
@Service
@RequiredArgsConstructor
public class AdminAfterSaleQueryService {

    private final AfterSaleTicketMapper ticketMapper;
    private final AdminTicketRowAssembler rowAssembler;

    /**
     * 工单分页：status 0/1/2/3（空为全部），keyword 模糊匹配 ticketNo / orderNo / reason。
     * 排序 created_at DESC、id DESC，同一秒用 id 兜底，翻页不重不漏。
     */
    public PageResult<AdminAfterSaleService.AdminTicketRow> list(Integer status, String keyword, PageQuery query) {
        AdminTicketRules.requireStatus(status);
        String kw = AdminTicketRules.plainKeyword(keyword);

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
        Page<AdminAfterSaleService.AdminTicketRow> out =
                new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(rowAssembler.assemble(page.getRecords()));
        return PageResult.of(out);
    }

    /** 工单详情；不存在 404「工单不存在」。 */
    public AdminAfterSaleService.AdminTicketRow detail(String ticketNo) {
        AfterSaleTicket ticket = requireTicket(ticketNo);
        return rowAssembler.assemble(List.of(ticket)).get(0);
    }

    private AfterSaleTicket requireTicket(String ticketNo) {
        AfterSaleTicket ticket = ticketMapper.selectByTicketNo(AdminTicketRules.requireTicketNo(ticketNo));
        if (ticket == null) {
            throw new BizException(ResultCode.NOT_FOUND, "工单不存在");
        }
        return ticket;
    }
}
