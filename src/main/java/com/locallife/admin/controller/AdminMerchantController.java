package com.locallife.admin.controller;

import com.locallife.admin.service.AdminMerchantService;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.service.MerchantService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

/**
 * 平台后台商家管理。
 * <p>
 * 做查询、启停、单店佣金率设置和入驻审核：不做新增/删除，也不改商家其它字段。
 * 这里的 merchantId 只用于管理端查询，不涉及商户 token；商户侧身份仍由
 * {@code MerchantAuthInterceptor} / {@code MerchantGuard} 校验。
 * <p>
 * 停用是条件更新 {@code id}，不清理任何缓存——C 端列表/详情按 {@code status=1} 过滤，
 * 商户登录与 {@code MerchantGuard} 每次请求都回库查 {@code merchant.status}，停用即时生效。
 * 佣金率只影响之后生成的结算账单；写操作统一由管理端操作审计日志留痕。
 */
@RestController
@RequestMapping("/api/admin/merchants")
@RequiredArgsConstructor
public class AdminMerchantController {

    private final AdminGuard adminGuard;
    private final MerchantService merchantService;
    private final AdminMerchantService adminMerchantService;

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "状态不正确")
            @Max(value = 1, message = "状态不正确") Integer status) {}

    /** 单店佣金率：null 表示恢复全局 settlement.commission-rate。 */
    public record UpdateCommissionRequest(BigDecimal commissionRate) {}

    /** 入驻审核：approved=true 通过、false 驳回；remark 是给商家看的驳回原因，≤200 字。 */
    public record AuditRequest(
            @NotNull(message = "请选择审核结果") Boolean approved,
            String remark) {}

    /** 列表：keyword 匹配 name/address，status/openStatus 为空表示全部；按 id DESC。 */
    @GetMapping
    public R<PageResult<Merchant>> list(@RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) Integer status,
                                        @RequestParam(required = false) Integer openStatus,
                                        PageQuery page) {
        adminGuard.require();
        return R.ok(merchantService.adminList(keyword, status, openStatus, page));
    }

    /**
     * 商家详情：基础信息 + 单店/生效佣金率 + 商品、员工、券、订单、核销、待打款统计。
     * 包含已停用/待开业商家；id 不存在返回 NOT_FOUND「商家不存在」。
     */
    @GetMapping("/{id}")
    public R<AdminMerchantService.AdminMerchantDetail> detail(@PathVariable Long id) {
        adminGuard.require();
        return R.ok(adminMerchantService.detail(id));
    }

    /**
     * 设置单店佣金率：0-1、最多 4 位小数；传 null 表示恢复全局配置。
     * 非法值 PARAM_ERROR；商家不存在 NOT_FOUND。返回更新后的详情。
     */
    @PatchMapping("/{id}/commission")
    public R<AdminMerchantService.AdminMerchantDetail> updateCommission(
            @PathVariable Long id,
            @RequestBody UpdateCommissionRequest req) {
        adminGuard.require();
        return R.ok(adminMerchantService.updateCommission(id, req.commissionRate()));
    }

    /** 启停商家：0 停用、1 正常；id 不存在时返回 NOT_FOUND。 */
    @PatchMapping("/{id}/status")
    public R<Merchant> updateStatus(@PathVariable Long id,
                                    @RequestBody @Valid UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(merchantService.adminUpdateStatus(id, req.status()));
    }

    /** 入驻待审核列表：只返回 audit_status=0 的商家，新提交的在前。 */
    @GetMapping("/audit/pending")
    public R<PageResult<Merchant>> pendingAudit(PageQuery page) {
        adminGuard.require();
        return R.ok(merchantService.pendingAudit(page));
    }

    /**
     * 入驻审核：通过或驳回，并记录审核时间与备注；返回更新后的商家。
     * <p>
     * 已通过审核的商家不允许重复审核（PARAM_ERROR「该商家已通过审核」），
     * 以免把正在经营的店改成驳回、让商家下次登录直接被拦。驳回后可再审核为通过。
     */
    @PostMapping("/{id}/audit")
    public R<Merchant> audit(@PathVariable Long id,
                             @RequestBody @Valid AuditRequest req) {
        adminGuard.require();
        return R.ok(adminMerchantService.audit(id, req.approved(), req.remark()));
    }
}
