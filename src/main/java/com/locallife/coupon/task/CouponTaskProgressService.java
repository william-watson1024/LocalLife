package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * V2 的读取进度与批次暂存。
 * <p>
 * 批次按 {@code taskId + batchNo} 隔离，而不是全任务一个 Set：分发消息重投时可以重读
 * 同一批，处理成功后再删；全局 Set 一旦 {@code SPOP} 出去就找不回来了。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskProgressService {

    private final StringRedisTemplate redis;
    private final CouponTaskProperties properties;

    /**
     * 解析锁：多实例下同一任务只允许一个实例解析。
     * Redis 故障时拒绝解析（任务保持 PARSING，由恢复任务稍后重试），避免两个实例同时写失败表。
     */
    public boolean tryParseLock(Long taskId) {
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(CouponTaskKeys.parseLock(taskId), "1", Duration.ofMinutes(10));
            return Boolean.TRUE.equals(ok);
        } catch (RuntimeException e) {
            log.error("[定向发券] 获取解析锁失败，拒绝解析 taskId={}", taskId, e);
            throw new IllegalStateException("解析锁不可用，拒绝解析 taskId=" + taskId, e);
        }
    }

    public void unlockParse(Long taskId) {
        try {
            redis.delete(CouponTaskKeys.parseLock(taskId));
        } catch (RuntimeException e) {
            log.warn("[定向发券] 释放解析锁失败 taskId={}", taskId, e);
        }
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, properties.getProgressTtlHours()));
    }

    public boolean tryReaderLock(Long taskId) {
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(CouponTaskKeys.readerLock(taskId), "1", Duration.ofMinutes(10));
            return Boolean.TRUE.equals(ok);
        } catch (RuntimeException e) {
            // 多实例部署下不能 fail-open：拿不到锁宁可不读，交给 MQ 重投与看门狗兜底
            log.error("[定向发券V2] 获取读取锁失败，拒绝读取 taskId={}", taskId, e);
            throw new IllegalStateException("读取锁不可用，拒绝读取 taskId=" + taskId, e);
        }
    }

    public void refreshReaderLock(Long taskId) {
        try {
            redis.expire(CouponTaskKeys.readerLock(taskId), Duration.ofMinutes(10));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 续读取锁失败 taskId={}", taskId, e);
        }
    }

    public void unlockReader(Long taskId) {
        try {
            redis.delete(CouponTaskKeys.readerLock(taskId));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 释放读取锁失败 taskId={}", taskId, e);
        }
    }

    public void markReadRow(Long taskId, int row) {
        try {
            redis.opsForHash().put(CouponTaskKeys.progress(taskId), "row", String.valueOf(row));
            redis.expire(CouponTaskKeys.progress(taskId), ttl());
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 写读取进度失败，删除可能无 TTL 的缓存 taskId={} row={}", taskId, row, e);
            deleteQuietly(CouponTaskKeys.progress(taskId));
        }
    }

    public boolean readerDone(Long taskId) {
        try {
            return Boolean.TRUE.equals(redis.opsForHash().hasKey(CouponTaskKeys.progress(taskId), "reader_done"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void markReaderDone(Long taskId) {
        try {
            redis.opsForHash().put(CouponTaskKeys.progress(taskId), "reader_done", "1");
            redis.expire(CouponTaskKeys.progress(taskId), ttl());
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 写 reader_done 失败，删除可能无 TTL 的缓存 taskId={}", taskId, e);
            deleteQuietly(CouponTaskKeys.progress(taskId));
        }
    }

    public void stage(Long taskId, int batchNo, List<CouponTaskExcelService.Row> rows) {
        if (rows.isEmpty()) return;
        String[] members = rows.stream()
                .map(r -> r.rowNo() + ":" + r.userId())
                .toArray(String[]::new);
        try {
            redis.opsForSet().add(CouponTaskKeys.batch(taskId, batchNo), members);
            redis.expire(CouponTaskKeys.batch(taskId, batchNo), ttl());
        } catch (RuntimeException e) {
            // 写成功但 expire 失败会留下永久 key：删掉批次缓存，让任务重读这一批
            deleteQuietly(CouponTaskKeys.batch(taskId, batchNo));
            throw new IllegalStateException("批次暂存失败", e);
        }
    }

    public Set<String> batchMembers(Long taskId, int batchNo) {
        try {
            return redis.opsForSet().members(CouponTaskKeys.batch(taskId, batchNo));
        } catch (RuntimeException e) {
            throw new IllegalStateException("读取批次暂存失败", e);
        }
    }

    public void deleteBatch(Long taskId, int batchNo) {
        try {
            redis.delete(CouponTaskKeys.batch(taskId, batchNo));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 删除批次失败 taskId={} batch={}", taskId, batchNo, e);
        }
    }

    public void markCancelled(Long taskId) {
        try {
            redis.opsForValue().set(CouponTaskKeys.cancel(taskId), "1", ttl());
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 写取消标记失败 taskId={}", taskId, e);
        }
    }

    public boolean cancelled(Long taskId) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(CouponTaskKeys.cancel(taskId)));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void clear(Long taskId) {
        // 三个 key 各自独立清理：单个 delete 失败不能跳过其余 key，否则锁/取消标记可能长期滞留
        deleteQuietly(CouponTaskKeys.progress(taskId));
        deleteQuietly(CouponTaskKeys.cancel(taskId));
        deleteQuietly(CouponTaskKeys.readerLock(taskId));
    }

    private void deleteQuietly(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 清理缓存失败 key={}", key, e);
        }
    }
}
