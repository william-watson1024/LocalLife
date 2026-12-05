package com.locallife.common.config;

import com.locallife.auth.AuthInterceptor;
import com.locallife.common.security.AdminAuditInterceptor;
import com.locallife.common.security.AdminAuthInterceptor;
import com.locallife.common.security.AdminPermissionInterceptor;
import com.locallife.merchant.auth.MerchantAuthInterceptor;
import com.locallife.merchant.auth.MerchantPermissionInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final AdminAuthInterceptor adminAuthInterceptor;
    private final AdminAuditInterceptor adminAuditInterceptor;
    private final AdminPermissionInterceptor adminPermissionInterceptor;
    private final MerchantAuthInterceptor merchantAuthInterceptor;
    private final MerchantPermissionInterceptor merchantPermissionInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                // 商户端、管理端都是独立身份：C 端拦截器整段不进，分别由商户/管理端拦截器接管。
                // 这样 C 端 token 不会参与管理端请求，旧 admin token（type=user/is_admin）也不会被误认。
                .excludePathPatterns("/api/auth/**", "/api/merchant/**", "/api/admin/**",
                        "/api/payments/callback/**", "/api/health",
                        "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error");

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

        // 商户登录、自助注册、注册页品类下拉这三条放行；其它 /api/merchant/** 必须带商户 token
        registry.addInterceptor(merchantAuthInterceptor)
                .addPathPatterns("/api/merchant/**")
                .excludePathPatterns("/api/merchant/auth/login",
                        "/api/merchant/auth/register",
                        "/api/merchant/auth/categories");

        // 角色权限必须排在身份拦截器之后：它会读 MerchantContext 里的 role。
        // 三个公开接口同样排除，否则没有商户上下文会被当成「无权限」。
        registry.addInterceptor(merchantPermissionInterceptor)
                .addPathPatterns("/api/merchant/**")
                .excludePathPatterns("/api/merchant/auth/login",
                        "/api/merchant/auth/register",
                        "/api/merchant/auth/categories");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("*")
                .allowedHeaders("*");
    }
}
