package com.locallife.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.auth.JwtUtil;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final SmsService smsService;

    public record LoginResult(String token, Long userId, String nickname, boolean isAdmin) {}

    /**
     * 个人中心资料。phone 是本人手机号，完整返回；不包含 password_hash。
     * createdAt 用于「注册时间」展示，前端只读。
     */
    public record Profile(Long userId, String phone, String nickname, boolean isAdmin,
                          LocalDateTime createdAt) {}

    public LoginResult register(String phone, String code, String password, String nickname) {
        // 先验码，再查重：不让没拿到码的人探测手机号是否已注册
        smsService.verifyCode(phone, code);

        Long exists = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "该手机号已注册，请直接登录");
        }

        User u = new User();
        u.setPhone(phone);
        String trimmed = nickname == null ? "" : nickname.trim();
        u.setNickname(StringUtils.hasText(trimmed) ? trimmed : "用户" + phone.substring(phone.length() - 4));
        u.setPasswordHash(passwordEncoder.encode(password));
        u.setStatus(0);
        userMapper.insert(u);
        return toResult(u);
    }

    public LoginResult login(String phone, String password) {
        User u = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
        if (u == null || !passwordEncoder.matches(password, u.getPasswordHash())) {
            // 不能用 401：前端把 401 当作会话过期，会清掉本地 token 并提示「登录已过期」。
            throw new BizException(ResultCode.LOGIN_FAILED, "手机号或密码错误");
        }
        // 状态校验放在密码校验之后：密码不对的人只会看到「手机号或密码错误」，
        // 知道密码的人（本人）才配得到「已被禁用」这个更具体的提示。
        if (u.getStatus() == null || u.getStatus() != 0) {
            throw new BizException(ResultCode.LOGIN_FAILED, "账号已被禁用，请联系管理员");
        }
        return toResult(u);
    }

    /**
     * 当前登录用户的资料。userId 只从 {@code UserContext} 取，不接受调用方传 id。
     * <p>
     * 理论上 {@code UserGuard} 已经在这个请求里确认过用户存在且可用；
     * 这里再按主键取一次并做空值兜底，避免绕过拦截器直接调用时把 null 当成资料返回。
     */
    public Profile profile(Long userId) {
        return toProfile(requireUser(userId));
    }

    /**
     * 修改昵称：trim 后 1-8 个字符，空串/超长一律 PARAM_ERROR。
     * 不在这里校验手机号或状态——身份和可用性由 AuthInterceptor + UserGuard 负责。
     */
    public Profile updateNickname(Long userId, String nickname) {
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录");
        }
        String trimmed = nickname == null ? "" : nickname.trim();
        if (trimmed.isEmpty() || trimmed.length() > 8) {
            throw new BizException(ResultCode.PARAM_ERROR, "昵称长度为 1-8 个字符");
        }

        User update = new User();
        update.setId(userId);
        update.setNickname(trimmed);
        // MyBatis-Plus updateById 默认忽略 null 字段，只会 SET nickname + updated_at
        userMapper.updateById(update);
        return profile(userId);
    }

    /**
     * 修改当前用户密码。
     * <p>
     * 旧密码用 {@code matches} 校验，错误给可读提示；新旧不能相同（明文比较即可：
     * 旧密码刚刚校验过 hash，和它一字不差的新密码必然也匹配旧 hash）。
     * <p>
     * 注意项目 JWT 无状态、不带版本号，也没有黑名单：改密后已签发的旧 token
     * 在过期（默认 12 小时）前仍然有效，不会把其他设备上的登录踢下线。
     * 本期不做 token 版本机制，这里只更新 password_hash，下次登录才必须用新密码。
     * 和商户 {@code MerchantAuthService.changePassword} 的行为保持一致。
     */
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        User u = requireUser(userId);
        if (!passwordEncoder.matches(oldPassword, u.getPasswordHash())) {
            throw new BizException(ResultCode.BIZ_ERROR, "原密码不正确");
        }
        if (newPassword.equals(oldPassword)) {
            throw new BizException(ResultCode.BIZ_ERROR, "新密码不能与原密码相同");
        }

        User update = new User();
        update.setId(userId);
        update.setPasswordHash(passwordEncoder.encode(newPassword));
        userMapper.updateById(update);
        log.info("user password changed, userId={}", userId);
    }

    /**
     * 忘记密码：先校验短信验证码，再按手机号找用户并落新 hash。
     * <p>
     * 验证码失败沿用 {@link SmsService#verifyCode} 的原有提示（过期/错误/次数过多）；
     * 码通过之后说明调用方已持有该手机号，才明确告知「该手机号未注册」，方便其换号或去注册。
     * 本方法不发送短信，发码仍由 {@code /api/auth/sms/send} 负责（需要滑块 passToken）。
     * <p>
     * 同样不做旧 token 失效：JWT 没有版本号，重置后其他设备在过期前仍能继续用。
     */
    public void resetPassword(String phone, String code, String newPassword) {
        smsService.verifyCode(phone, code);

        User u = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
        if (u == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该手机号未注册");
        }

        User update = new User();
        update.setId(u.getId());
        update.setPasswordHash(passwordEncoder.encode(newPassword));
        userMapper.updateById(update);
        // 只打 userId + 脱敏手机号，绝不打印密码或密码 hash
        log.info("user password reset, userId={}, phone={}", u.getId(), maskPhone(phone));
    }

    private User requireUser(Long userId) {
        User u = userId == null ? null : userMapper.selectById(userId);
        if (u == null) {
            // token 验签通过但用户已被删除：和 UserGuard 保持一致，按会话失效处理
            throw new BizException(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private Profile toProfile(User u) {
        return new Profile(
                u.getId(),
                u.getPhone(),
                u.getNickname(),
                u.getIsAdmin() != null && u.getIsAdmin() == 1,
                u.getCreatedAt());
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) return "***";
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private LoginResult toResult(User u) {
        return new LoginResult(
                jwtUtil.generate(u.getId(), u.getPhone()),
                u.getId(),
                u.getNickname(),
                u.getIsAdmin() != null && u.getIsAdmin() == 1);
    }
}