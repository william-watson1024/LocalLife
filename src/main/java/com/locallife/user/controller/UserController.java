package com.locallife.user.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.R;
import com.locallife.user.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端个人中心：查看/修改本人资料、修改密码。
 * <p>
 * 这里的 userId 永远从 {@link UserContext} 取（AuthInterceptor 已验签并查库确认用户可用），
 * 入参不接受 id，避免越权读写别人的资料。
 * <p>
 * 改密只更新 password_hash。项目 JWT 无状态、没有版本号/黑名单，旧 token
 * 在过期前仍然有效——和商户改密的行为一致，本接口不负责踢下线。
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    /**
     * nickname 的 trim 后 1-8 字符在 Service 里判断：注解校验的是原始值，
     * 而实际落库的是 trim 之后的值（"  小明  " 应该算 2 个字）。
     */
    public record UpdateProfileReq(
            @NotBlank(message = "请输入昵称") String nickname) {}

    public record ChangePasswordReq(
            @NotBlank(message = "请输入原密码")
            @Size(min = 6, max = 32, message = "原密码长度为 6-32 位") String oldPassword,
            @NotBlank(message = "请输入新密码")
            @Size(min = 6, max = 32, message = "新密码长度为 6-32 位") String newPassword) {}

    /** 当前用户资料：{ userId, phone, nickname, isAdmin, createdAt }。phone 是本人手机号，完整返回。 */
    @GetMapping("/me")
    public R<UserService.Profile> me() {
        return R.ok(userService.profile(UserContext.userId()));
    }

    /** 修改昵称：trim 后 1-8 字符，返回更新后的完整资料。 */
    @PutMapping("/me")
    public R<UserService.Profile> updateMe(@RequestBody @Valid UpdateProfileReq req) {
        return R.ok(userService.updateNickname(UserContext.userId(), req.nickname()));
    }

    /**
     * 修改密码：需要登录，只改当前 token 对应用户。
     * <p>
     * 旧密码错误返回 BIZ_ERROR「原密码不正确」；新旧相同返回 BIZ_ERROR「新密码不能与原密码相同」。
     * 成功后旧 token 在过期前仍可使用（无 token 版本号），下次登录必须用新密码。
     */
    @PutMapping("/password")
    public R<Void> changePassword(@RequestBody @Valid ChangePasswordReq req) {
        userService.changePassword(UserContext.userId(), req.oldPassword(), req.newPassword());
        return R.ok();
    }
}
