package com.locallife.coupon.task;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 定向发券 V2 进度与批次暂存的单元测试：Redis key 契约、TTL clamp 与“Redis 故障时的降级语义”。
 * <p>
 * 这个类不碰数据库，只负责把进度、读取锁、取消标记和批次成员暂存在 Redis 里。它的价值在于
 * 故障语义：抢锁 fail-open、读进度/完成标记/取消标记降级、批次暂存的异常必须带 cause 上抛；
 * 同时所有 key 与 TTL 都是跨实例共享的契约，拼错或 clamp 失效会造成锁永久占用或 key 泄漏。
 */
class CouponTaskProgressServiceTest {

    private static final Long TASK_ID = 7L;
    private static final int BATCH_NO = 2;

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private HashOperations<String, Object, Object> hashOps;
    private SetOperations<String, String> setOps;
    private CouponTaskProperties properties;
    private CouponTaskProgressService service;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        hashOps = mock(HashOperations.class);
        setOps = mock(SetOperations.class);
        properties = new CouponTaskProperties();
        service = new CouponTaskProgressService(redis, properties);
    }

    // ------------------------------------------------------------ key formats

    @Test
    @DisplayName("K-1 progressKey：coupon:task:<id>:progress")
    void progressKeyUsesProgressSuffix() {
        assertEquals("coupon:task:7:progress", CouponTaskProgressService.progressKey(7L));
    }

    @Test
    @DisplayName("K-2 progressKey：taskId 为 null 时拼出 coupon:task:null:progress，不抛异常")
    void progressKeyHandlesNullTaskId() {
        assertEquals("coupon:task:null:progress", CouponTaskProgressService.progressKey(null));
    }

    @Test
    @DisplayName("K-3 batchKey：coupon:task:<id>:batch:<batchNo>")
    void batchKeyUsesBatchSuffix() {
        assertEquals("coupon:task:7:batch:3", CouponTaskProgressService.batchKey(7L, 3));
    }

    @Test
    @DisplayName("K-4 batchKey：null taskId 与 0/负数 batchNo 直接拼接")
    void batchKeyHandlesNullAndNegativeBatchNo() {
        assertAll(
                () -> assertEquals("coupon:task:null:batch:0", CouponTaskProgressService.batchKey(null, 0)),
                () -> assertEquals("coupon:task:7:batch:-1", CouponTaskProgressService.batchKey(7L, -1)));
    }

    // ----------------------------------------------------------- parse lock

    @Test
    @DisplayName("P-1 解析锁：setIfAbsent(parse-lock, \"1\", 10 分钟) 成功返回 true")
    void tryParseLockAcquiresWithTenMinuteTtl() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        assertTrue(service.tryParseLock(TASK_ID));

        verify(valueOps, times(1)).setIfAbsent(
                "coupon:task:7:parse-lock", "1", Duration.ofMinutes(10));
        verify(redis, never()).delete(anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = {false})
    @DisplayName("P-2 setIfAbsent 返回 false/null：拿不到解析锁，只有 TRUE 才算成功")
    void tryParseLockReturnsFalseOtherwise(Boolean result) {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(result);

        assertFalse(service.tryParseLock(TASK_ID));
    }

    @Test
    @DisplayName("P-3 Redis 异常：解析锁直接抛 IllegalStateException（拒绝解析，不 fail-open）")
    void tryParseLockThrowsWhenRedisFails() {
        when(redis.opsForValue()).thenThrow(new RuntimeException("redis down"));

        assertThrows(IllegalStateException.class, () -> service.tryParseLock(TASK_ID));
    }

    @Test
    @DisplayName("P-4 unlockParse：delete(parse-lock) 一次")
    void unlockParseDeletesLockKey() {
        when(redis.delete(anyString())).thenReturn(true);

        service.unlockParse(TASK_ID);

        verify(redis, times(1)).delete("coupon:task:7:parse-lock");
    }

    @Test
    @DisplayName("P-5 unlockParse 遇到 Redis 异常：静默吞掉")
    void unlockParseSwallowsRedisFailure() {
        when(redis.delete(anyString())).thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.unlockParse(TASK_ID));
    }

    // ---------------------------------------------------------- tryReaderLock

    @Test
    @DisplayName("T-1 抢锁成功：setIfAbsent(lockKey, \"1\", 10 分钟) 且不调用 expire")
    void tryReaderLockAcquiresWithTenMinuteTtl() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        assertTrue(service.tryReaderLock(TASK_ID));

        verify(redis, times(1)).opsForValue();
        verify(valueOps, times(1)).setIfAbsent(
                "coupon:task:7:reader-lock", "1", Duration.ofMinutes(10));
        verify(redis, never()).expire(anyString(), any(Duration.class));
        verify(redis, never()).delete(anyString());
    }

    @Test
    @DisplayName("T-2 锁已被占：setIfAbsent 返回 false 时不能拿到读取权")
    void tryReaderLockReturnsFalseWhenLockTaken() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        assertFalse(service.tryReaderLock(TASK_ID));
    }

    @Test
    @DisplayName("T-3 setIfAbsent 返回 null：只有 Boolean.TRUE 才算成功")
    void tryReaderLockReturnsFalseWhenResultNull() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(null);

        assertFalse(service.tryReaderLock(TASK_ID));
    }

    @Test
    @DisplayName("T-4 Redis 故障：拒绝读取并抛 IllegalStateException，不再 fail-open")
    void tryReaderLockRejectsWhenRedisFails() {
        RuntimeException failure = new RuntimeException("redis down");

        when(redis.opsForValue()).thenThrow(failure);
        IllegalStateException first = assertThrows(IllegalStateException.class,
                () -> service.tryReaderLock(TASK_ID));
        assertSame(failure, first.getCause());

        doReturn(valueOps).when(redis).opsForValue();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenThrow(failure);
        assertThrows(IllegalStateException.class, () -> service.tryReaderLock(TASK_ID));
    }

    // ------------------------------------------------------ refreshReaderLock

    @Test
    @DisplayName("R-1 续锁：expire(lockKey, 10 分钟) 且只操作锁 key")
    void refreshReaderLockExpiresLock() {
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);

        service.refreshReaderLock(TASK_ID);

        verify(redis, times(1)).expire("coupon:task:7:reader-lock", Duration.ofMinutes(10));
        verify(redis, times(1)).expire(anyString(), any(Duration.class));
        verify(redis, never()).opsForValue();
        verify(redis, never()).delete(anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = {false})
    @DisplayName("R-2 expire 返回 false/null：无异常，仍只调用一次")
    void refreshReaderLockIgnoresExpireResult(Boolean expired) {
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(expired);

        assertDoesNotThrow(() -> service.refreshReaderLock(TASK_ID));
        verify(redis, times(1)).expire("coupon:task:7:reader-lock", Duration.ofMinutes(10));
    }

    @Test
    @DisplayName("R-3 expire 抛 Redis 异常：静默吞掉")
    void refreshReaderLockSwallowsRedisFailure() {
        when(redis.expire(anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.refreshReaderLock(TASK_ID));
    }

    // ----------------------------------------------------------- unlockReader

    @Test
    @DisplayName("U-1 释放锁：delete(lockKey) 一次")
    void unlockReaderDeletesLock() {
        when(redis.delete(anyString())).thenReturn(true);

        service.unlockReader(TASK_ID);

        verify(redis, times(1)).delete("coupon:task:7:reader-lock");
        verify(redis, times(1)).delete(anyString());
        verify(redis, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("U-2 delete 抛 Redis 异常：静默吞掉")
    void unlockReaderSwallowsRedisFailure() {
        when(redis.delete(anyString())).thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.unlockReader(TASK_ID));
    }

    // ------------------------------------------------------------ markReadRow

    @Test
    @DisplayName("M-1 正常写进度：put(progress, \"row\", \"42\") 后 expire 168 小时")
    void markReadRowWritesRowAndTtl() {
        stubHashOps();
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);

        service.markReadRow(TASK_ID, 42);

        InOrder ordered = inOrder(hashOps, redis);
        ordered.verify(hashOps, times(1)).put("coupon:task:7:progress", "row", "42");
        ordered.verify(redis, times(1)).expire("coupon:task:7:progress", Duration.ofHours(168));
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -5L, 1L})
    @DisplayName("M-2 TTL 下限 clamp：0/-5/1 小时都写成 1 小时")
    void markReadRowClampsTtl(long configuredHours) {
        properties.setProgressTtlHours(configuredHours);
        stubHashOps();
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);

        service.markReadRow(TASK_ID, 42);

        verify(redis, times(1)).expire("coupon:task:7:progress", Duration.ofHours(1));
    }

    @Test
    @DisplayName("M-3 put 抛 Redis 异常：静默吞掉，expire 不执行")
    void markReadRowSwallowsPutFailure() {
        stubHashOps();
        doThrow(new RuntimeException("redis down"))
                .when(hashOps).put(anyString(), anyString(), anyString());

        assertDoesNotThrow(() -> service.markReadRow(TASK_ID, 42));
        verify(redis, never()).expire(anyString(), any(Duration.class));
        verify(redis, times(1)).delete("coupon:task:7:progress");
    }

    @Test
    @DisplayName("M-4 expire 抛 Redis 异常：删除无 TTL 的缓存，不留永久 key")
    void markReadRowDeletesKeyWhenExpireFails() {
        stubHashOps();
        when(redis.expire(anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.markReadRow(TASK_ID, 42));
        verify(hashOps, times(1)).put("coupon:task:7:progress", "row", "42");
        verify(redis, times(1)).delete("coupon:task:7:progress");
    }

    // ------------------------------------------------------------- readerDone

    @Test
    @DisplayName("E-1 已完成：hash hasKey(progress, \"reader_done\") 为 TRUE 时返回 true")
    void readerDoneReturnsTrue() {
        stubHashOps();
        when(hashOps.hasKey("coupon:task:7:progress", "reader_done")).thenReturn(true);

        assertTrue(service.readerDone(TASK_ID));
        verify(hashOps, times(1)).hasKey("coupon:task:7:progress", "reader_done");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = {false})
    @DisplayName("E-2 未完成或返回 null：只有 TRUE 为真")
    void readerDoneReturnsFalseOtherwise(Boolean hasKeyResult) {
        stubHashOps();
        when(hashOps.hasKey("coupon:task:7:progress", "reader_done")).thenReturn(hasKeyResult);

        assertFalse(service.readerDone(TASK_ID));
    }

    @Test
    @DisplayName("E-3 hasKey 抛 Redis 异常：返回 false")
    void readerDoneReturnsFalseOnRedisFailure() {
        stubHashOps();
        when(hashOps.hasKey(anyString(), anyString())).thenThrow(new RuntimeException("redis down"));

        assertFalse(service.readerDone(TASK_ID));
    }

    // ---------------------------------------------------------- markReaderDone

    @Test
    @DisplayName("F-1 写完成标记：put(progress, \"reader_done\", \"1\") 后 expire 168 小时")
    void markReaderDoneWritesFlagAndTtl() {
        stubHashOps();
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);

        service.markReaderDone(TASK_ID);

        InOrder ordered = inOrder(hashOps, redis);
        ordered.verify(hashOps, times(1)).put("coupon:task:7:progress", "reader_done", "1");
        ordered.verify(redis, times(1)).expire("coupon:task:7:progress", Duration.ofHours(168));
    }

    @Test
    @DisplayName("F-1b markReaderDone TTL clamp：progressTtlHours=0 时写 1 小时")
    void markReaderDoneClampsTtl() {
        properties.setProgressTtlHours(0L);
        stubHashOps();
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);

        service.markReaderDone(TASK_ID);

        verify(redis, times(1)).expire("coupon:task:7:progress", Duration.ofHours(1));
    }

    @Test
    @DisplayName("F-2 put 抛 Redis 异常：静默吞掉，expire 不执行")
    void markReaderDoneSwallowsPutFailure() {
        stubHashOps();
        doThrow(new RuntimeException("redis down"))
                .when(hashOps).put(anyString(), anyString(), anyString());

        assertDoesNotThrow(() -> service.markReaderDone(TASK_ID));
        verify(redis, never()).expire(anyString(), any(Duration.class));
        verify(redis, times(1)).delete("coupon:task:7:progress");
    }

    @Test
    @DisplayName("F-3 markReaderDone 的 expire 失败：删除无 TTL 的缓存")
    void markReaderDoneDeletesKeyWhenExpireFails() {
        stubHashOps();
        when(redis.expire(anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.markReaderDone(TASK_ID));
        verify(redis, times(1)).delete("coupon:task:7:progress");
    }

    // ------------------------------------------------------------------ stage

    @Test
    @DisplayName("S-1 正常暂存：成员格式 rowNo:userId，按列表顺序一次 add 后 expire")
    void stageWritesMemberArrayAndTtl() {
        stubSetOps();
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);
        List<CouponTaskExcelService.Row> rows = List.of(
                new CouponTaskExcelService.Row(7, 42L),
                new CouponTaskExcelService.Row(8, 43L));

        service.stage(5L, BATCH_NO, rows);

        InOrder ordered = inOrder(setOps, redis);
        ordered.verify(setOps, times(1)).add(
                eq("coupon:task:5:batch:2"), aryEq(new String[]{"7:42", "8:43"}));
        ordered.verify(redis, times(1)).expire("coupon:task:5:batch:2", Duration.ofHours(168));
    }

    @Test
    @DisplayName("S-1b stage TTL clamp：progressTtlHours=0 时批次 Set 也只保留 1 小时")
    void stageClampsTtl() {
        properties.setProgressTtlHours(0L);
        stubSetOps();
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(true);

        service.stage(5L, BATCH_NO, List.of(new CouponTaskExcelService.Row(7, 42L)));

        verify(redis, times(1)).expire("coupon:task:5:batch:2", Duration.ofHours(1));
    }

    @Test
    @DisplayName("S-2 空 rows：直接 no-op，不访问 Redis 的 Set 与 expire")
    void stageEmptyRowsIsNoOp() {
        service.stage(5L, BATCH_NO, List.of());

        verifyNoInteractions(setOps);
        verify(redis, never()).opsForSet();
        verify(redis, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("S-3 add 失败：包装为 IllegalStateException(\"批次暂存失败\")，cause 为原异常")
    void stageWrapsRedisFailure() {
        stubSetOps();
        RuntimeException failure = new RuntimeException("redis down");
        doThrow(failure).when(setOps).add(anyString(), any(String[].class));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.stage(5L, BATCH_NO, List.of(new CouponTaskExcelService.Row(7, 42L))));

        assertEquals("批次暂存失败", thrown.getMessage());
        assertSame(failure, thrown.getCause());
        verify(redis, never()).expire(anyString(), any(Duration.class));
        verify(redis, times(1)).delete("coupon:task:5:batch:2");
    }

    @Test
    @DisplayName("S-4 rows 为 null 或含 null 元素：抛 NullPointerException，Redis 无交互")
    void stageRejectsNullRows() {
        List<CouponTaskExcelService.Row> rowsWithNull = Collections.singletonList(null);

        assertThrows(NullPointerException.class, () -> service.stage(5L, BATCH_NO, null));
        assertThrows(NullPointerException.class, () -> service.stage(5L, BATCH_NO, rowsWithNull));
        verifyNoInteractions(redis, setOps);
    }

    // ----------------------------------------------------------- batchMembers

    @Test
    @DisplayName("B-1 正常读取：原样返回 members 的 Set，key 精确")
    void batchMembersReturnsMembers() {
        stubSetOps();
        Set<String> members = Set.of("7:42", "8:43");
        when(setOps.members("coupon:task:5:batch:2")).thenReturn(members);

        assertSame(members, service.batchMembers(5L, BATCH_NO));
        verify(setOps, times(1)).members("coupon:task:5:batch:2");
    }

    @Test
    @DisplayName("B-2 members 返回 null：原样返回 null，不兜底成空集合")
    void batchMembersReturnsNull() {
        stubSetOps();
        when(setOps.members("coupon:task:5:batch:2")).thenReturn(null);

        assertNull(service.batchMembers(5L, BATCH_NO));
    }

    @Test
    @DisplayName("B-3 members 抛 Redis 异常：包装为 IllegalStateException(\"读取批次暂存失败\")")
    void batchMembersWrapsRedisFailure() {
        stubSetOps();
        RuntimeException failure = new RuntimeException("redis down");
        when(setOps.members(anyString())).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.batchMembers(5L, BATCH_NO));

        assertEquals("读取批次暂存失败", thrown.getMessage());
        assertSame(failure, thrown.getCause());
    }

    // ------------------------------------------------------------ deleteBatch

    @Test
    @DisplayName("X-1 正常删除：delete(batchKey) 一次")
    void deleteBatchDeletesKey() {
        when(redis.delete(anyString())).thenReturn(true);

        service.deleteBatch(5L, BATCH_NO);

        verify(redis, times(1)).delete("coupon:task:5:batch:2");
    }

    @Test
    @DisplayName("X-2 delete 抛 Redis 异常：静默吞掉")
    void deleteBatchSwallowsRedisFailure() {
        when(redis.delete(anyString())).thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.deleteBatch(5L, BATCH_NO));
    }

    // ----------------------------------------------------------- markCancelled

    @Test
    @DisplayName("C-1 写取消标记：set(cancelKey, \"1\", 168 小时)，不单独 expire")
    void markCancelledWritesFlagWithTtl() {
        when(redis.opsForValue()).thenReturn(valueOps);

        service.markCancelled(TASK_ID);

        verify(valueOps, times(1)).set("coupon:task:7:cancel", "1", Duration.ofHours(168));
        verify(redis, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("C-2 取消标记 TTL clamp：progressTtlHours=0 时写 1 小时")
    void markCancelledClampsTtl() {
        properties.setProgressTtlHours(0L);
        when(redis.opsForValue()).thenReturn(valueOps);

        service.markCancelled(TASK_ID);

        verify(valueOps, times(1)).set("coupon:task:7:cancel", "1", Duration.ofHours(1));
    }

    @Test
    @DisplayName("C-3 set 抛 Redis 异常：静默吞掉")
    void markCancelledSwallowsRedisFailure() {
        when(redis.opsForValue()).thenReturn(valueOps);
        doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));

        assertDoesNotThrow(() -> service.markCancelled(TASK_ID));
    }

    // --------------------------------------------------------------- cancelled

    @Test
    @DisplayName("A-1 已取消：hasKey(cancelKey) 为 TRUE 时返回 true")
    void cancelledReturnsTrue() {
        when(redis.hasKey("coupon:task:7:cancel")).thenReturn(true);

        assertTrue(service.cancelled(TASK_ID));
        verify(redis, times(1)).hasKey("coupon:task:7:cancel");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = {false})
    @DisplayName("A-2 未取消或返回 null：只有 TRUE 为真")
    void cancelledReturnsFalseOtherwise(Boolean hasKeyResult) {
        when(redis.hasKey("coupon:task:7:cancel")).thenReturn(hasKeyResult);

        assertFalse(service.cancelled(TASK_ID));
    }

    @Test
    @DisplayName("A-3 hasKey 抛 Redis 异常：返回 false，不误判为已取消")
    void cancelledReturnsFalseOnRedisFailure() {
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));

        assertFalse(service.cancelled(TASK_ID));
    }

    // ------------------------------------------------------------------ clear

    @Test
    @DisplayName("L-1 正常清理：依次 delete progress → cancel → reader-lock，不删批次 key")
    void clearDeletesThreeKeysInOrder() {
        when(redis.delete(anyString())).thenReturn(true);

        service.clear(TASK_ID);

        InOrder ordered = inOrder(redis);
        ordered.verify(redis, times(1)).delete("coupon:task:7:progress");
        ordered.verify(redis, times(1)).delete("coupon:task:7:cancel");
        ordered.verify(redis, times(1)).delete("coupon:task:7:reader-lock");

        verify(redis, times(3)).delete(anyString());
        verify(redis, never()).delete(argThat((String key) -> key != null && key.contains(":batch:")));
    }

    @Test
    @DisplayName("L-2 第一个 delete 抛异常：吞掉后继续删 cancel/lock，不中断清理")
    void clearContinuesAfterFirstDeleteFailure() {
        when(redis.delete("coupon:task:7:progress")).thenThrow(new RuntimeException("redis down"));
        when(redis.delete("coupon:task:7:cancel")).thenReturn(true);
        when(redis.delete("coupon:task:7:reader-lock")).thenReturn(true);

        assertDoesNotThrow(() -> service.clear(TASK_ID));
        verify(redis, times(1)).delete("coupon:task:7:progress");
        verify(redis, times(1)).delete("coupon:task:7:cancel");
        verify(redis, times(1)).delete("coupon:task:7:reader-lock");
    }

    @Test
    @DisplayName("L-3 第二个 delete 抛异常：progress 已删，lock 仍继续删除")
    void clearContinuesAfterSecondDeleteFailure() {
        when(redis.delete("coupon:task:7:progress")).thenReturn(true);
        when(redis.delete("coupon:task:7:cancel")).thenThrow(new RuntimeException("redis down"));
        when(redis.delete("coupon:task:7:reader-lock")).thenReturn(true);

        assertDoesNotThrow(() -> service.clear(TASK_ID));
        verify(redis, times(1)).delete("coupon:task:7:progress");
        verify(redis, times(1)).delete("coupon:task:7:cancel");
        verify(redis, times(1)).delete("coupon:task:7:reader-lock");
    }

    @Test
    @DisplayName("L-4 delete 返回 false：返回值被忽略，三个 key 仍依次删除")
    void clearIgnoresFalseDeleteResult() {
        when(redis.delete(anyString())).thenReturn(false);

        assertDoesNotThrow(() -> service.clear(TASK_ID));
        InOrder ordered = inOrder(redis);
        ordered.verify(redis, times(1)).delete("coupon:task:7:progress");
        ordered.verify(redis, times(1)).delete("coupon:task:7:cancel");
        ordered.verify(redis, times(1)).delete("coupon:task:7:reader-lock");

        verify(redis, times(3)).delete(anyString());
        verify(redis, never()).delete(argThat((String key) -> key != null && key.contains(":batch:")));
    }

    // ---------------------------------------------------------------- helpers

    private void stubHashOps() {
        when(redis.<Object, Object>opsForHash()).thenReturn(hashOps);
    }

    private void stubSetOps() {
        when(redis.opsForSet()).thenReturn(setOps);
    }
}
