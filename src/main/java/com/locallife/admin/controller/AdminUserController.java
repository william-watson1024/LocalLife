package com.locallife.admin.controller;

import com.locallife.admin.service.AdminUserService;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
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
 * 平台后台的用户管理。
 * <p>
 * 只做查询和启停：不新增/删除用户、不改密码、不写审计表。
 * 列表包含管理员账号（用 {@code isAdmin} 标记），但 {@code PATCH status} 只能作用于普通用户，
 * 管理员账号一律 403——避免在用户管理页把唯一的运维入口锁死。
 * <p>
 * 禁用不清理缓存：C 端 {@code UserGuard} 每个请求都回库校验 {@code user.status}，
 * 下一次请求即失效。本接口全部由 {@link AdminGuard} 校验管理员身份。
 */
@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class AdminUserController {

    private final AdminGuard adminGuard;
    private final AdminUserService adminUserService;

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "状态不正确")
            @Max(value = 1, message = "状态不正确") Integer status) {}

    /**
     * 用户分页。
     * <p>
     * keyword 模糊匹配 phone / nickname；status 0 正常 / 1 禁用；admin 0 普通 / 1 管理员，
     * 两者为空表示全部；按 id DESC。返回字段不含 passwordHash，手机号脱敏。
     */
    @GetMapping
    public R<PageResult<AdminUserService.AdminUserRow>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) Integer admin,
            PageQuery page) {
        adminGuard.require();
        return R.ok(adminUserService.list(keyword, status, admin, page));
    }

    /**
     * 用户详情：手机号完整返回，附带订单/退款/评价/收藏统计与最近 5 单。
     * 不存在返回 NOT_FOUND「用户不存在」。
     */
    @GetMapping("/{id}")
    public R<AdminUserService.AdminUserDetail> detail(@PathVariable Long id) {
        adminGuard.require();
        return R.ok(adminUserService.detail(id));
    }

    /**
     * 启用（0）/ 禁用（1）普通用户，返回更新后的列表行。
     * 管理员账号 403「管理员账号不能在这里禁用」；操作自己 403「不能禁用自己」；
     * 用户不存在 404「用户不存在」。
     */
    @PatchMapping("/{id}/status")
    public R<AdminUserService.AdminUserRow> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid UpdateStatusRequest req) {
        adminGuard.require();
        // 管理端身份已迁到 admin_user，不再对应 user 行：这里不存在「操作人==目标用户」，
        // 传 null 关闭旧的自禁用判断，避免 admin_user.id 与 user.id 撞号误伤普通用户。
        return R.ok(adminUserService.updateStatus(null, id, req.status()));
    }
}
