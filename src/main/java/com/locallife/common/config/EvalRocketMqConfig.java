package com.locallife.common.config;

import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 评测专用 RocketMQ 占位配置。
 * <p>
 * 评测环境不启动 RocketMQ，启动参数会排除 {@code RocketMQAutoConfiguration}；
 * 发布类仍依赖 {@code RocketMQTemplate}，因此这里提供一个不启动 producer 的空模板。
 * 评测场景不触发消息发布，公开环境不激活 {@code eval} profile，不受影响。
 */
@Configuration(proxyBeanMethods = false)
@Profile("eval")
public class EvalRocketMqConfig {

    @Bean
    @ConditionalOnMissingBean(name = "rocketMQTemplate")
    public RocketMQTemplate rocketMQTemplate() {
        return new RocketMQTemplate();
    }
}
