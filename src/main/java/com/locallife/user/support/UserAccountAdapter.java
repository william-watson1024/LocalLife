package com.locallife.user.support;

import com.locallife.auth.UserAccountPort;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * {@link UserAccountPort} 的 user 侧实现：auth 的身份 Guard 只依赖端口，账号数据仍在 user 模块。
 */
@Component
@RequiredArgsConstructor
public class UserAccountAdapter implements UserAccountPort {

    private final UserMapper userMapper;

    @Override
    public UserAccount find(Long userId) {
        User user = userId == null ? null : userMapper.selectById(userId);
        return user == null ? null : new UserAccount(user.getStatus(), user.getIsAdmin());
    }
}
