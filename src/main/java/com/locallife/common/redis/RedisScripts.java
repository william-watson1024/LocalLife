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

    /** 只清理仍匹配本次请求标识的幂等状态，避免误删已完成结果或后来请求的认领。 */
    @Bean
    public RedisScript<Long> releaseOrderIdempotent() {
        return script("lua/order_idempotent_release.lua", Long.class);
    }

    /** 通行证「校验 + 删除」原子化，堵住并发重复消费 */
    @Bean
    public RedisScript<Long> sliderConsume() {
        return script("lua/slider_consume.lua", Long.class);
    }

    /** 短信验证码「校验 + 消费 + 错误计数」原子化 */
    @Bean
    public RedisScript<List<Object>> smsVerify() {
        return listScript("lua/sms_verify.lua");
    }

    /** 下发短信验证码：写码 + 清空错误计数原子化 */
    @Bean
    public RedisScript<Long> smsIssue() {
        return script("lua/sms_issue.lua", Long.class);
    }

    /** 秒杀活动缓存初始化：key 不存在才写，避免覆盖已扣库存 */
    @Bean
    public RedisScript<Long> seckillInit() {
        return script("lua/seckill_init.lua", Long.class);
    }

    /** 秒杀预扣：时间窗 + claimId 幂等 + 用户限领 + 扣库存原子化 */
    @Bean
    public RedisScript<List<Object>> seckillClaim() {
        return listScript("lua/seckill_claim.lua");
    }

    /** 秒杀失败补偿：回补库存/用户次数，claim 置失败并移出 pending */
    @Bean
    public RedisScript<Long> seckillCompensate() {
        return script("lua/seckill_compensate.lua", Long.class);
    }

    /** pending 检查和 stock 写入原子化，避免对账覆盖新预扣 */
    @Bean
    public RedisScript<Long> seckillReconcile() {
        return script("lua/seckill_reconcile.lua", Long.class);
    }

    /** 定向发券库存预扣：GET + 比较 + DECRBY 原子化 */
    @Bean
    public RedisScript<Long> couponTaskStock() {
        return script("lua/coupon_task_stock.lua", Long.class);
    }

    private <T> DefaultRedisScript<T> script(String location, Class<T> type) {
        DefaultRedisScript<T> s = new DefaultRedisScript<>();
        s.setLocation(new ClassPathResource(location));
        s.setResultType(type);
        return s;
    }

    /**
     * Lua 数组结果脚本：返回多行回复，resultType 必须保持 {@code List}，
     * Spring Data Redis 才会按 MULTI 反序列化成 List。元素类型运行时被擦除，
     * 由调用方逐项按 Number/String 读取，所以这里只在工厂方法里做一次强转收口。
     */
    private static RedisScript<List<Object>> listScript(String location) {
        DefaultRedisScript<List<Object>> s = new DefaultRedisScript<>();
        s.setLocation(new ClassPathResource(location));
        s.setResultType((Class<List<Object>>) (Class<?>) List.class);
        return s;
    }
}
