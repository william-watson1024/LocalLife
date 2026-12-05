package com.locallife.common.config;

import com.locallife.auth.AuthInterceptor;
import com.locallife.merchant.auth.MerchantAuthInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final MerchantAuthInterceptor merchantAuthInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                // 商户端是独立身份：C 端拦截器不进 /api/merchant，由商户拦截器接管
                .excludePathPatterns("/api/auth/**", "/api/merchant/**", "/api/payments/callback/**",
                        "/api/health", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error");

        // 商户登录、自助注册、注册页品类下拉这三条放行；其它 /api/merchant/** 必须带商户 token
        registry.addInterceptor(merchantAuthInterceptor)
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
