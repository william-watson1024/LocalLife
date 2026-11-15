package com.locallife.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.auth.JwtUtil;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final SmsService smsService;

    public record LoginResult(String token, Long userId, String nickname, boolean isAdmin) {}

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

    private LoginResult toResult(User u) {
        return new LoginResult(
                jwtUtil.generate(u.getId(), u.getPhone()),
                u.getId(),
                u.getNickname(),
                u.getIsAdmin() != null && u.getIsAdmin() == 1);
    }
}