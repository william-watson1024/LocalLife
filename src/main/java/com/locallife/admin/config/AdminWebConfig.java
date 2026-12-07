package com.locallife.admin.config;

import com.locallife.admin.security.AdminAuditInterceptor;
import com.locallife.admin.security.AdminAuthInterceptor;
import com.locallife.common.security.AdminPermissionInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 管理端拦截器注册：身份 -> 审计 -> 角色权限，顺序不能换。
 * <p>
 * 身份拦截器写入 AdminContext；审计在 preHandle 取操作人，权限读取 AdminContext 的 role。
 */
@Configuration
@RequiredArgsConstructor
public class AdminWebConfig implements WebMvcConfigurer {

    private final AdminAuthInterceptor adminAuthInterceptor;
    private final AdminAuditInterceptor adminAuditInterceptor;
    private final AdminPermissionInterceptor adminPermissionInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 管理端身份：只认 admin_user 签发的 type=admin token，登录接口本身没有 token。
        // 必须注册在审计/权限拦截器之前，后两者都依赖它写入的 AdminContext。
        registry.addInterceptor(adminAuthInterceptor)
                .addPathPatterns("/api/admin/**")
                .excludePathPatterns("/api/admin/auth/login");

        // 审计注册在管理端身份之后：preHandle 依赖 AdminContext 取操作人，管理端登录没有身份，排除。
        registry.addInterceptor(adminAuditInterceptor)
                .addPathPatterns("/api/admin/**")
                .excludePathPatterns("/api/admin/auth/login");

        // 角色权限排在审计之后：无权限的写请求也会走审计的 afterCompletion 记成功=0，
        // 同时必须排在 AdminAuth 之后，否则读不到 AdminContext 里的 role。
        registry.addInterceptor(adminPermissionInterceptor)
                .addPathPatterns("/api/admin/**")
                .excludePathPatterns("/api/admin/auth/login");
    }
}
