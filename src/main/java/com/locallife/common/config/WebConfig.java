package com.locallife.common.config;

import com.locallife.auth.AuthInterceptor;
import com.locallife.common.security.AdminAuditInterceptor;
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
    private final AdminAuditInterceptor adminAuditInterceptor;
    private final MerchantAuthInterceptor merchantAuthInterceptor;
    private final MerchantPermissionInterceptor merchantPermissionInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                // 商户端是独立身份：C 端拦截器不进 /api/merchant，由商户拦截器接管。
                // 管理端登录没有 token，必须放行；其余 /api/admin/** 仍由 AuthInterceptor + AdminGuard 保护。
                .excludePathPatterns("/api/auth/**", "/api/merchant/**", "/api/admin/auth/login",
                        "/api/payments/callback/**", "/api/health",
                        "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error");

        // 审计必须注册在 AuthInterceptor 之后：preHandle 依赖它写入的 UserContext 取管理员身份，
        // 而 afterCompletion 里上下文已经被清掉。管理端登录没有身份，排除。
        registry.addInterceptor(adminAuditInterceptor)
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
