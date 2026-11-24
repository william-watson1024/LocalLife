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

    public static String progressKey(Long taskId) {
        return "coupon:task:" + taskId + ":progress";
    }

    public static String batchKey(Long taskId, int batchNo) {
        return "coupon:task:" + taskId + ":batch:" + batchNo;
    }

    private static String lockKey(Long taskId) {
        return "coupon:task:" + taskId + ":reader-lock";
    }

    private static String cancelKey(Long taskId) {
        return "coupon:task:" + taskId + ":cancel";
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, properties.getProgressTtlHours()));
    }

    public boolean tryReaderLock(Long taskId) {
        try {
            Boolean ok = redis.opsForValue().setIfAbsent(lockKey(taskId), "1", Duration.ofMinutes(10));
            return Boolean.TRUE.equals(ok);
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 获取读取锁失败 taskId={}", taskId, e);
            return true; // Redis 故障时退化为单实例执行，不把任务卡死
        }
    }

    public void refreshReaderLock(Long taskId) {
        try {
            redis.expire(lockKey(taskId), Duration.ofMinutes(10));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 续读取锁失败 taskId={}", taskId, e);
        }
    }

    public void unlockReader(Long taskId) {
        try {
            redis.delete(lockKey(taskId));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 释放读取锁失败 taskId={}", taskId, e);
        }
    }

    public Integer readRow(Long taskId) {
        try {
            Object value = redis.opsForHash().get(progressKey(taskId), "row");
            return value == null ? null : Integer.valueOf(String.valueOf(value));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public void markReadRow(Long taskId, int row) {
        try {
            redis.opsForHash().put(progressKey(taskId), "row", String.valueOf(row));
            redis.expire(progressKey(taskId), ttl());
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 写读取进度失败 taskId={} row={}", taskId, row, e);
        }
    }

    public boolean readerDone(Long taskId) {
        try {
            return Boolean.TRUE.equals(redis.opsForHash().hasKey(progressKey(taskId), "reader_done"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void markReaderDone(Long taskId) {
        try {
            redis.opsForHash().put(progressKey(taskId), "reader_done", "1");
            redis.expire(progressKey(taskId), ttl());
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 写 reader_done 失败 taskId={}", taskId, e);
        }
    }

    public void stage(Long taskId, int batchNo, List<CouponTaskExcelService.Row> rows) {
        if (rows.isEmpty()) return;
        String[] members = rows.stream()
                .map(r -> r.rowNo() + ":" + r.userId())
                .toArray(String[]::new);
        try {
            redis.opsForSet().add(batchKey(taskId, batchNo), members);
            redis.expire(batchKey(taskId, batchNo), ttl());
        } catch (RuntimeException e) {
            throw new IllegalStateException("批次暂存失败", e);
        }
    }

    public Set<String> batchMembers(Long taskId, int batchNo) {
        try {
            return redis.opsForSet().members(batchKey(taskId, batchNo));
        } catch (RuntimeException e) {
            throw new IllegalStateException("读取批次暂存失败", e);
        }
    }

    public void deleteBatch(Long taskId, int batchNo) {
        try {
            redis.delete(batchKey(taskId, batchNo));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 删除批次失败 taskId={} batch={}", taskId, batchNo, e);
        }
    }

    public void markCancelled(Long taskId) {
        try {
            redis.opsForValue().set(cancelKey(taskId), "1", ttl());
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 写取消标记失败 taskId={}", taskId, e);
        }
    }

    public boolean cancelled(Long taskId) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(cancelKey(taskId)));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void clear(Long taskId) {
        try {
            redis.delete(progressKey(taskId));
            redis.delete(cancelKey(taskId));
            redis.delete(lockKey(taskId));
        } catch (RuntimeException e) {
            log.warn("[定向发券V2] 清理任务缓存失败 taskId={}", taskId, e);
        }
    }
}
