package com.locallife.admin.controller;

import com.locallife.admin.service.AdminAccountService;
import com.locallife.auth.AdminContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
 * 管理端账号管理（仅超级管理员）。
 * <p>
 * 路径权限由 {@code AdminPermissionInterceptor} 兜底（未知 {@code /api/admin/**} 默认仅 SUPER），
 * 这里再调 {@link AdminGuard#require()} 做纵深防御。
 * <p>
 * 保护规则在 {@link AdminAccountService}：
 * <ul>
 *   <li>不能修改自己的角色/状态，避免把自己锁在门外；改自己的展示名允许；</li>
 *   <li>不能把最后一个「启用中的超级管理员」降级或禁用；</li>
 *   <li>目标不存在 404「管理员不存在」；账号重复 1000「账号已存在」。</li>
 * </ul>
 * 所有返回都不包含 passwordHash。
 */
@RestController
@RequestMapping("/api/admin/admins")
@RequiredArgsConstructor
public class AdminAdminController {

    private final AdminGuard adminGuard;
    private final AdminAccountService adminAccountService;

    public record CreateReq(
            @NotBlank(message = "请输入账号")
            @Size(min = 3, max = 32, message = "账号长度为 3-32 位") String username,
            @NotBlank(message = "请输入密码")
            @Size(min = 6, max = 32, message = "密码长度为 6-32 位") String password,
            @NotBlank(message = "请输入姓名")
            @Size(max = 32, message = "姓名长度为 1-32 个字符") String name,
            @NotNull(message = "请选择角色")
            @Min(value = 1, message = "角色不正确") @Max(value = 3, message = "角色不正确") Integer role) {}

    /** name/role/status 均可选；为空表示不修改。 */
    public record UpdateReq(
            @Size(min = 1, max = 32, message = "姓名长度为 1-32 个字符") String name,
            @Min(value = 1, message = "角色不正确") @Max(value = 3, message = "角色不正确") Integer role,
            @Min(value = 0, message = "状态不正确") @Max(value = 1, message = "状态不正确") Integer status) {}

    public record ResetPasswordReq(
            @NotBlank(message = "请输入新密码")
            @Size(min = 6, max = 32, message = "新密码长度为 6-32 位") String newPassword) {}

    /** 账号分页：keyword 匹配 username/name；按 id DESC。 */
    @GetMapping
    public R<PageResult<AdminAccountService.AdminRow>> list(
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(adminAccountService.list(keyword, page));
    }

    /** 新建管理员：username 3-32 唯一、password 6-32、name 1-32、role 1-3。 */
    @PostMapping
    public R<AdminAccountService.AdminRow> create(@RequestBody @Valid CreateReq req) {
        adminGuard.require();
        return R.ok(adminAccountService.create(
                req.username(), req.password(), req.name(), req.role()));
    }

    /** 修改姓名/角色/状态；不能改自己的角色/状态，不能禁用或降级最后一个启用 SUPER。 */
    @PatchMapping("/{id}")
    public R<AdminAccountService.AdminRow> update(@PathVariable Long id,
                                                  @RequestBody @Valid UpdateReq req) {
        adminGuard.require();
        return R.ok(adminAccountService.update(
                AdminContext.adminId(), id, req.name(), req.role(), req.status()));
    }

    /** 超级管理员重置任意管理员的密码；不要求旧密码，旧 token 在过期前仍有效。 */
    @PostMapping("/{id}/reset-password")
    public R<Void> resetPassword(@PathVariable Long id,
                                 @RequestBody @Valid ResetPasswordReq req) {
        adminGuard.require();
        adminAccountService.resetPassword(id, req.newPassword());
        return R.ok();
    }
}
