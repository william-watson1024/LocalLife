package com.locallife.admin.controller;

import com.locallife.admin.service.AdminAfterSaleQueryService;
import com.locallife.admin.service.AdminAfterSaleService;
import com.locallife.common.security.AdminContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台后台的售后工单管理（运营 / 超级管理员）。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 控制：{@code /api/admin/after-sales}
 * 已加入运营白名单，财务不可访问；这里再调 {@link AdminGuard#require()} 做纵深防御。
 * 处理人取当前管理员 {@link AdminContext#adminId()}，不接受请求体传入。
 * <p>
 * 不联动退款单、不群发站内信：工单只是诉求与处理记录，资金动作仍走退款链路。
 */
@RestController
@RequestMapping("/api/admin/after-sales/tickets")
@RequiredArgsConstructor
public class AdminAfterSaleController {

    private final AdminGuard adminGuard;
    private final AdminAfterSaleQueryService adminAfterSaleQueryService;
    private final AdminAfterSaleService adminAfterSaleService;

    /**
     * 处理参数：status / adminReply 都可选，但至少传一个。
     * status 只允许 0待处理 / 1处理中 / 2已解决 / 3已关闭；adminReply 最多 1000 字。
     */
    public record UpdateRequest(
            @Min(value = 0, message = "工单状态不正确")
            @Max(value = 3, message = "工单状态不正确") Integer status,
            @Size(max = 1000, message = "回复内容最多 1000 字") String adminReply) {}

    /** 工单分页：status 0/1/2/3（空为全部），keyword 匹配工单号/订单号/问题描述。 */
    @GetMapping
    public R<PageResult<AdminAfterSaleService.AdminTicketRow>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(adminAfterSaleQueryService.list(status, keyword, page));
    }

    /** 工单详情；不存在 404「工单不存在」。 */
    @GetMapping("/{ticketNo}")
    public R<AdminAfterSaleService.AdminTicketRow> detail(@PathVariable String ticketNo) {
        adminGuard.require();
        return R.ok(adminAfterSaleQueryService.detail(ticketNo));
    }

    /**
     * 处理工单：改状态和/或回复，返回处理后的详情。
     * 发生处理即记录 {@code admin_id = 当前管理员} 并刷新 {@code updated_at}。
     */
    @PatchMapping("/{ticketNo}")
    public R<AdminAfterSaleService.AdminTicketRow> update(
            @PathVariable String ticketNo,
            @RequestBody @Valid UpdateRequest req) {
        adminGuard.require();
        return R.ok(adminAfterSaleService.update(ticketNo, AdminContext.adminId(),
                req.status(), req.adminReply()));
    }
}
