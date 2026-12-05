package com.locallife.merchant.controller;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.R;
import com.locallife.merchant.service.MerchantStaffService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 商户店员管理。
 * <p>
 * 整个 {@code /api/merchant/staff/**} 由 {@code MerchantPermissionInterceptor} 限定为店长专属，
 * 这里不再重复判断角色；merchantId / staffId 都从 token 取，请求体里不接受。
 * 列表返回的 DTO 不含 passwordHash。
 */
@RestController
@RequestMapping("/api/merchant/staff")
@RequiredArgsConstructor
public class MerchantStaffController {

    private final MerchantStaffService staffService;

    @GetMapping
    public R<List<MerchantStaffService.StaffRow>> list() {
        return R.ok(staffService.list(MerchantContext.merchantId()));
    }

    @PostMapping
    public R<MerchantStaffService.StaffRow> create(
            @RequestBody @Valid MerchantStaffService.CreateStaffRequest req) {
        return R.ok(staffService.create(MerchantContext.merchantId(), req));
    }

    @PatchMapping("/{id}")
    public R<MerchantStaffService.StaffRow> update(
            @PathVariable Long id,
            @RequestBody @Valid MerchantStaffService.UpdateStaffRequest req) {
        return R.ok(staffService.update(MerchantContext.merchantId(),
                MerchantContext.staffId(), id, req));
    }

    @PostMapping("/{id}/reset-password")
    public R<Void> resetPassword(
            @PathVariable Long id,
            @RequestBody @Valid MerchantStaffService.ResetPasswordRequest req) {
        staffService.resetPassword(MerchantContext.merchantId(), id, req.newPassword());
        return R.ok();
    }
}
