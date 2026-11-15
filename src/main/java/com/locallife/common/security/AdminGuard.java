package com.locallife.common.security;

import com.locallife.auth.UserContext;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 管理员校验。
 * <p>
 * 现在只有一个布尔位（{@code user.is_admin}），够用且不引入 RBAC 的复杂度：
 * 退款、对账这类运维数据不该让普通用户看到。
 * 以后要细分权限（商家、运营、财务），再换成角色表。
 */
@Component
@RequiredArgsConstructor
public class AdminGuard {

    private final UserMapper userMapper;

    public void require() {
        Long userId = UserContext.userId();
        User user = userId == null ? null : userMapper.selectById(userId);
        if (user == null || user.getIsAdmin() == null || user.getIsAdmin() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "需要管理员权限");
        }
    }
}
