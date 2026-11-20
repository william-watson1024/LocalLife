package com.locallife.common.redis;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.autoconfigure.data.redis.RedisConnectionDetails;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RedissonConfig {

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(RedisConnectionDetails connection, RedisProperties properties) {
        RedisConnectionDetails.Standalone server = connection.getStandalone();
        String url = properties.getUrl();
        boolean ssl = properties.getSsl().isEnabled() || (url != null && url.startsWith("rediss://"));
        String scheme = ssl ? "rediss://" : "redis://";

        Config config = new Config();
        // Redis 不可用时仍可启动，第一次用锁时再连。
        config.setLazyInitialization(true);
        SingleServerConfig redis = config.useSingleServer()
                .setAddress(scheme + server.getHost() + ":" + server.getPort())
                .setDatabase(server.getDatabase())
                .setUsername(connection.getUsername())
                .setPassword(connection.getPassword())
                .setConnectionMinimumIdleSize(1)
                .setRetryAttempts(0);
        if (properties.getTimeout() != null) {
            redis.setTimeout(Math.toIntExact(properties.getTimeout().toMillis()));
        }
        if (properties.getConnectTimeout() != null) {
            redis.setConnectTimeout(Math.toIntExact(properties.getConnectTimeout().toMillis()));
        }
        return Redisson.create(config);
    }
}
