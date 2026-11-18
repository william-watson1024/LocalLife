package com.locallife.common.redis;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

@Configuration
public class RedisScripts {

    /**
     * INCR + EXPIRE 原子执行。
     * 分开调用会有一个窗口：INCR 成功但 EXPIRE 失败 → 计数器永不过期 → 该手机号被永久限流。
     */
    @Bean
    public RedisScript<Long> incrWithTtl() {
        return script("lua/incr_with_ttl.lua", Long.class);
    }

    /** INCRBY + 首次设置过期，供验证码计数使用 */
    @Bean
    public RedisScript<Long> incrByWithTtl() {
        return script("lua/incrby_with_ttl.lua", Long.class);
    }

    /** 通行证「校验 + 删除」原子化，堵住并发重复消费 */
    @Bean
    public RedisScript<Long> sliderConsume() {
        return script("lua/slider_consume.lua", Long.class);
    }

    /** 短信验证码「校验 + 消费 + 错误计数」原子化 */
    @Bean
    @SuppressWarnings({"rawtypes", "unchecked"})
    public RedisScript<List> smsVerify() {
        return script("lua/sms_verify.lua", List.class);
    }

    /** 下发短信验证码：写码 + 清空错误计数原子化 */
    @Bean
    public RedisScript<Long> smsIssue() {
        return script("lua/sms_issue.lua", Long.class);
    }

    /**
     * 释放分布式锁：比对持有者再删。
     * 直接 DEL 会误删别人的锁——自己的锁刚好过期、别人刚拿到，这一 DEL 就把互斥破坏了。
     */
    @Bean
    public RedisScript<Long> releaseLock() {
        return script("lua/release_lock.lua", Long.class);
    }

    private <T> DefaultRedisScript<T> script(String location, Class<T> type) {
        DefaultRedisScript<T> s = new DefaultRedisScript<>();
        s.setLocation(new ClassPathResource(location));
        s.setResultType(type);
        return s;
    }
}