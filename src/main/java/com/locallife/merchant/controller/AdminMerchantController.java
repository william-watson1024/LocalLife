package com.locallife.merchant.controller;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台后台商家管理。
 * <p>
 * 只做查询和启停：不做审核/新增/删除，也不改表结构。
 * 这里的 merchantId 只用于管理端查询，不涉及商户 token；商户侧身份仍由
 * {@code MerchantAuthInterceptor} / {@code MerchantGuard} 校验。
 * <p>
 * 停用是条件更新 {@code id}，不清理任何缓存——C 端列表/详情按 {@code status=1} 过滤，
 * 商户登录与 {@code MerchantGuard} 每次请求都回库查 {@code merchant.status}，停用即时生效。
 */
@RestController
@RequestMapping("/api/admin/merchants")
@RequiredArgsConstructor
public class AdminMerchantController {

    private final AdminGuard adminGuard;
    private final MerchantService merchantService;

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "状态不正确")
            @Max(value = 1, message = "状态不正确") Integer status) {}

    /** 列表：keyword 匹配 name/address，status/openStatus 为空表示全部；按 id DESC。 */
    @GetMapping
    public R<PageResult<Merchant>> list(@RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) Integer status,
                                        @RequestParam(required = false) Integer openStatus,
                                        PageQuery page) {
        adminGuard.require();
        return R.ok(merchantService.adminList(keyword, status, openStatus, page));
    }

    /** 启停商家：0 停用、1 正常；id 不存在时返回 NOT_FOUND。 */
    @PatchMapping("/{id}/status")
    public R<Merchant> updateStatus(@PathVariable Long id,
                                    @RequestBody @Valid UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(merchantService.adminUpdateStatus(id, req.status()));
    }
}
