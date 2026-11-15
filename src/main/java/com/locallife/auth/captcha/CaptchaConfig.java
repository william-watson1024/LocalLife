package com.locallife.auth.captcha;

import cloud.tianai.captcha.application.DefaultImageCaptchaApplication;
import cloud.tianai.captcha.application.ImageCaptchaApplication;
import cloud.tianai.captcha.application.ImageCaptchaProperties;
import cloud.tianai.captcha.cache.impl.LocalCacheStore;
import cloud.tianai.captcha.generator.impl.StandardSliderImageCaptchaGenerator;
import cloud.tianai.captcha.interceptor.EmptyCaptchaInterceptor;
import cloud.tianai.captcha.resource.ResourceProviders;
import cloud.tianai.captcha.resource.ResourceStore;
import cloud.tianai.captcha.resource.common.model.dto.Resource;
import cloud.tianai.captcha.resource.common.model.dto.ResourceMap;
import cloud.tianai.captcha.resource.impl.DefaultImageCaptchaResourceManager;
import cloud.tianai.captcha.resource.impl.LocalMemoryResourceStore;
import cloud.tianai.captcha.resource.impl.provider.ClassPathResourceProvider;
import cloud.tianai.captcha.validator.impl.SimpleImageCaptchaValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * tianai-captcha 手动装配。
 * 只用核心包（纯 Java，不依赖 Spring），避免它自带的 Boot2 自动配置在 Boot3 下不生效。
 * <p>
 * 关键点：核心包不带任何模板和背景图，必须自己把 jar 里的 built-in 资源注册进 ResourceStore，
 * 否则会抛 "store中模板为空"。
 */
@Configuration
public class CaptchaConfig {

    private static final String TYPE = "SLIDER";
    private static final String CP = ClassPathResourceProvider.NAME;

    @Bean
    public ImageCaptchaApplication imageCaptchaApplication() {
        ResourceProviders providers = new ResourceProviders();
        providers.registerResourceProvider(new ClassPathResourceProvider());

        DefaultImageCaptchaResourceManager resourceManager =
                new DefaultImageCaptchaResourceManager(new LocalMemoryResourceStore(), providers);
        registerBuiltinResources(resourceManager.getResourceStore());

        StandardSliderImageCaptchaGenerator generator =
                new StandardSliderImageCaptchaGenerator(resourceManager);

        SimpleImageCaptchaValidator validator = new SimpleImageCaptchaValidator();
        LocalCacheStore cacheStore = new LocalCacheStore();

        ImageCaptchaProperties properties = new ImageCaptchaProperties();
        properties.setPrefix("ll-captcha");
        Map<String, Long> expire = new HashMap<>();
        expire.put("default", 120_000L);
        expire.put(TYPE, 120_000L);
        properties.setExpire(expire);

        return new DefaultImageCaptchaApplication(
                generator, validator, cacheStore, properties, new EmptyCaptchaInterceptor());
    }

    private void registerBuiltinResources(ResourceStore store) {
        // 背景图：jar 只自带 1 张，每张验证码都长一样，所以自己生成了 8 张抽象底图
        for (int i = 1; i <= 8; i++) {
            store.addResource(TYPE, new Resource(CP, "captcha/bg-" + i + ".png"));
        }

        // 滑块模板：key 必须用库里的常量（active.png / fixed.png），不能自己起名
        store.addTemplate(TYPE, template("slider_1"));
        store.addTemplate(TYPE, template("slider_2"));
    }

    private ResourceMap template(String name) {
        ResourceMap map = new ResourceMap();
        String base = "META-INF/cut-image/template/" + name + "/";
        map.put(StandardSliderImageCaptchaGenerator.TEMPLATE_ACTIVE_IMAGE_NAME,
                new Resource(CP, base + "active.png"));
        map.put(StandardSliderImageCaptchaGenerator.TEMPLATE_FIXED_IMAGE_NAME,
                new Resource(CP, base + "fixed.png"));
        return map;
    }
}