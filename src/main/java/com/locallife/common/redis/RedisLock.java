package com.locallife.common.redis;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 基于 Redis 的互斥锁，用来把「读 → 判断 → 写」这一段串行化。
 * <p>
 * 只解决一件事：同一把 key 同时只有一个持有者。不做可重入、不做等待队列、不做公平性——
 * 那三样都会把实现和代价抬上去，而这里要的只是「别让两个请求同时做同一个判断」。
 * <p>
 * 三条约定：
 * <ul>
 *   <li><b>拿着 owner 解锁</b>：锁的值是随机 owner，解锁用 Lua 比对后再删。
 *       直接 DEL 会误删别人的锁——自己的锁刚好过期、别人刚拿到，这一 DEL 就把互斥破坏了。</li>
 *   <li><b>TTL 是兜底不是预期</b>：正常路径在 finally 里释放；只有进程崩了才靠 TTL 自动解锁，
 *       所以 TTL 要明显大于临界区耗时，又不能大到让崩溃后的用户被锁太久。</li>
 *   <li><b>Redis 挂了不阻塞业务</b>：拿不到 Redis 时返回 {@link Acquire#UNAVAILABLE}，
 *       调用方按「本次不串行化」处理。串行化是防刷的加强项，不该成为下单的前置依赖。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisLock {

    public enum Acquire {
        /** 拿到了，用完必须 unlock */
        LOCKED,
        /** 别人持有，本次让路 */
        BUSY,
        /** Redis 不可用，本次没串行化 */
        UNAVAILABLE
    }

    private final StringRedisTemplate redis;
    private final RedisScript<Long> releaseLock;

    /**
     * 尝试加锁，不等待。
     * <p>
     * 不排队是刻意的：排队只是把线程挂在 Tomcat 里等同一把锁，既不能让请求更快，
     * 又会在热点用户上堆出一批线程。拿不到就让调用方给用户一个明确的「稍后重试」。
     */
    public Acquire tryLock(String key, String owner, Duration ttl) {
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(key, owner, ttl);
            return Boolean.TRUE.equals(ok) ? Acquire.LOCKED : Acquire.BUSY;
        } catch (RuntimeException e) {
            log.warn("[分布式锁] Redis 不可用，本次不串行化 key={}", key, e);
            return Acquire.UNAVAILABLE;
        }
    }

    /** 释放自己持有的锁；释放失败只能等 TTL，绝不让异常影响业务结果。 */
    public void unlock(String key, String owner) {
        try {
            redis.execute(releaseLock, List.of(key), owner);
        } catch (RuntimeException e) {
            log.warn("[分布式锁] 释放失败，等 TTL 自然过期 key={}", key, e);
        }
    }
}
