package com.locallife.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 全局 Web 配置：只保留 CORS。
 * <p>
 * 拦截器按身份域拆到各自的模块配置里：C 端在 {@code auth.config.AuthWebConfig}，
 * 管理端在 {@code admin.config.AdminWebConfig}，商户端在
 * {@code merchant.config.MerchantWebConfig}。common 不再反向依赖业务模块。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("*")
                .allowedHeaders("*");
    }
}
