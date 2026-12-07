package com.locallife.admin.security;

import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.auth.JwtUtil;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.security.AdminContext;
import com.locallife.common.security.AdminLogin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理端身份拦截器：只处理 {@code /api/admin/**}，登录接口在 {@code AdminWebConfig} 排除。
 * <p>
 * 和 C 端 {@code AuthInterceptor} 完全独立：
 * <ul>
 *   <li>只认 {@link JwtUtil#parseAdmin} 签发的 type=admin token；C 端/商户/旧 admin token 一律 401；</li>
 *   <li>token 只证明「签发时是谁」，每次请求回库查 {@code admin_user}，账号被禁用/删除后旧 token 立即失效；</li>
 *   <li>角色从库里读并放进 {@link AdminContext}，由 {@code AdminPermissionInterceptor} 做路径级权限。</li>
 * </ul>
 * 注册顺序必须在 {@code AdminPermissionInterceptor} / {@code AdminAuditInterceptor} 之前。
 */
@Component
@RequiredArgsConstructor
public class AdminAuthInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final AdminUserMapper adminUserMapper;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;

        AdminLogin login = parseAdminToken(req);
        AdminUser admin = loadEnabledAdmin(login);

        AdminContext.set(login, admin.getName(), admin.getRole());
        return true;
    }

    /** 从 Authorization 头解析 admin token；头缺失或 token 非法都抛 401。 */
    private AdminLogin parseAdminToken(HttpServletRequest req) {
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new BizException(ResultCode.UNAUTHORIZED, "missing admin token");
        }
        try {
            return jwtUtil.parseAdmin(header.substring(7).trim());
        } catch (Exception e) {
            // C 端 token、旧管理员 token、过期/伪造 token 一视同仁
            throw new BizException(ResultCode.UNAUTHORIZED, "invalid admin token");
        }
    }

    /** 回库确认账号仍然可用；禁用/删除后的旧 token 在这里失效。 */
    private AdminUser loadEnabledAdmin(AdminLogin login) {
        AdminUser admin = adminUserMapper.selectById(login.adminId());
        if (!isEnabled(admin)) {
            // 放在 try 外面：账号被禁用抛的 401 不能被当成「token 坏了」吞掉
            throw new BizException(ResultCode.UNAUTHORIZED, "管理员账号不可用，请重新登录");
        }
        return admin;
    }

    private static boolean isEnabled(AdminUser admin) {
        return admin != null && admin.getStatus() != null
                && admin.getStatus() == AdminUser.STATUS_ENABLED;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp,
                                Object handler, Exception ex) {
        AdminContext.clear();
    }
}
