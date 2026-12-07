package com.locallife.merchant.config;

import com.locallife.merchant.auth.MerchantAuthInterceptor;
import com.locallife.merchant.auth.MerchantPermissionInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 商户端拦截器注册：身份 -> 角色权限。
 * <p>
 * 角色权限必须排在身份拦截器之后：它会读 MerchantContext 里的 role。
 */
@Configuration
@RequiredArgsConstructor
public class MerchantWebConfig implements WebMvcConfigurer {

    private final MerchantAuthInterceptor merchantAuthInterceptor;
    private final MerchantPermissionInterceptor merchantPermissionInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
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
}
