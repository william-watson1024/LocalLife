package com.locallife.auth.config;

import com.locallife.auth.AuthInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * C 端身份拦截器注册。
 * <p>
 * 商户端、管理端都是独立身份：C 端拦截器整段不进，分别由商户/管理端拦截器接管。
 * 这样 C 端 token 不会参与管理端请求，旧 admin token（type=user/is_admin）也不会被误认。
 */
@Configuration
@RequiredArgsConstructor
public class AuthWebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/**", "/api/merchant/**", "/api/admin/**",
                        "/api/payments/callback/**", "/api/health",
                        "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error");
    }
}
