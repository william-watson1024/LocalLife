package com.locallife.coupon.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.coupon.service.PlatformCouponService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台券管理（运营 / 超级管理员）。
 * <p>
 * 平台券 = {@code coupon_template.merchant_id IS NULL}，全平台通用；列表只返回平台券，
 * 按 id 修改时也只允许平台券，商家券一律按「平台券不存在」处理。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 控制：{@code /api/admin/coupons}
 * 已加入运营白名单，财务不可访问；这里再调 {@link AdminGuard#require()} 做纵深防御。
 * <p>
 * C 端领券入口仍是 {@code GET /api/coupons/templates} 与
 * {@code POST /api/coupons/{templateId}/receive}，无需新增接口。
 */
@RestController
@RequestMapping("/api/admin/coupons")
@RequiredArgsConstructor
public class AdminPlatformCouponController {

    private final AdminGuard adminGuard;
    private final PlatformCouponService platformCouponService;

    /** 平台券分页：status 0 停用 / 1 启用（空为全部），keyword 模糊匹配券名称。 */
    @GetMapping
    public R<PageResult<PlatformCouponService.PlatformCouponRow>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(platformCouponService.list(status, keyword, page));
    }

    /** 新建平台券：固定 saleMode=1、merchantId=NULL、issuedCount=0。 */
    @PostMapping
    public R<PlatformCouponService.PlatformCouponRow> create(
            @RequestBody @Valid PlatformCouponService.CreateRequest req) {
        adminGuard.require();
        return R.ok(platformCouponService.create(req));
    }

    /** 编辑平台券：所有字段可选，totalCount 不得小于已发放数量。 */
    @PatchMapping("/{id}")
    public R<PlatformCouponService.PlatformCouponRow> update(
            @PathVariable Long id,
            @RequestBody @Valid PlatformCouponService.UpdateRequest req) {
        adminGuard.require();
        return R.ok(platformCouponService.update(id, req));
    }

    /** 平台券启停：0 停用 / 1 启用。 */
    @PatchMapping("/{id}/status")
    public R<PlatformCouponService.PlatformCouponRow> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid PlatformCouponService.UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(platformCouponService.updateStatus(id, req.status()));
    }
}
