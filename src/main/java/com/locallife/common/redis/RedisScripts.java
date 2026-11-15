package com.locallife.common.redis;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

@Configuration
public class RedisScripts {

    /**
     * INCR + EXPIRE 原子执行。
     * 分开调用会有一个窗口：INCR 成功但 EXPIRE 失败 → 计数器永不过期 → 该手机号被永久限流。
     */
    @Bean
    public RedisScript<Long> incrWithTtl() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/incr_with_ttl.lua"));
        script.setResultType(Long.class);
        return script;
    }
}