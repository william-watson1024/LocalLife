package com.locallife.common.security;

import com.locallife.auth.AdminContext;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.springframework.stereotype.Component;

/**
 * 管理端身份的兜底校验。
 * <p>
 * 真正的认证在 {@link AdminAuthInterceptor}：它校验 admin token 并把身份放进 {@link AdminContext}；
 * 角色权限在 {@code AdminPermissionInterceptor}：它按角色 + 路径前缀决定能不能进来。
 * 这里只确认「当前请求确实有一个管理端身份」，不查库、不再看 {@code user.is_admin}。
 * <p>
 * 保留 {@code adminGuard.require()} 调用是为了纵深防御：以后某个 controller 被挪到
 * {@code /api/admin/**} 之外、或拦截器排除规则误配时，至少不会把管理接口裸奔出去。
 */
@Component
public class AdminGuard {

    public void require() {
        if (AdminContext.adminId() == null) {
            throw new BizException(ResultCode.FORBIDDEN, "需要管理员权限");
        }
    }
}
