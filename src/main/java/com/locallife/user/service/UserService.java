package com.locallife.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.auth.JwtUtil;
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

    public record LoginResult(String token, Long userId, String nickname) {}

    public LoginResult register(String phone, String password, String nickname) {
        Long exists = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "phone already registered");
        }
        User u = new User();
        u.setPhone(phone);
        u.setNickname(StringUtils.hasText(nickname) ? nickname : "user" + phone.substring(phone.length() - 4));
        u.setPasswordHash(passwordEncoder.encode(password));
        u.setStatus(0);
        userMapper.insert(u);
        return toResult(u);
    }

    public LoginResult login(String phone, String password) {
        User u = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
        if (u == null || !passwordEncoder.matches(password, u.getPasswordHash())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "bad phone or password");
        }
        return toResult(u);
    }

    private LoginResult toResult(User u) {
        return new LoginResult(jwtUtil.generate(u.getId(), u.getPhone()), u.getId(), u.getNickname());
    }
}