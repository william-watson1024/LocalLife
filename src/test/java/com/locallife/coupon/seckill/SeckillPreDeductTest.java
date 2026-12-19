package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 秒杀预扣的单元测试：时间窗、活动缓存重建、Lua 返回码归一化与消息过期时间推导。
 * <p>
 * 预扣是秒杀链路里唯一“先扣 Redis 库存再落消息”的高风险点：前置时间窗判错会把请求放进未开始/已结束的
 * 活动，Lua 返回码映射错会返回错误文案，重建路径写错会重复重建或把异常吞成系统错误；消息的
 * claimAt/expireAt/claimCount 又直接决定后续发券的有效期与限领。这里按 25 个规格测试点逐一锁定。
 */
class SeckillPreDeductTest {

    private static final Long TEMPLATE_ID = 9L;
    private static final Long USER_ID = 42L;
    private static final CanonicalId CLAIM_ID = CanonicalId.of("claim-0001");
    private static final CanonicalId ATTEMPT_ID = CanonicalId.of("attempt-01");
    private static final String UNAVAILABLE = "秒杀服务暂不可用，请稍后再试";
    private static final List<String> EXPECTED_KEYS = List.of(
            "seckill:coupon:9",
            "seckill:coupon:9:users",
            "seckill:claim:claim-0001",
            "seckill:coupon:9:pending",
            "seckill:attempt:attempt-01");

    private StringRedisTemplate redis;
    private SeckillMetaStore metaStore;
    private RedisScript<List<Object>> script;
    private SeckillPreDeduct service;
    private SeckillClaimContext context;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        metaStore = mock(SeckillMetaStore.class);
        script = mock(RedisScript.class);
        service = new SeckillPreDeduct(redis, metaStore, script);
        ReflectionTestUtils.setField(service, "claimTtlHours", 168L);
        context = new SeckillClaimContext(CLAIM_ID, ATTEMPT_ID, USER_ID, TEMPLATE_ID);
    }

    // ------------------------------------------------- SeckillMeta time semantics

    @Test
    @DisplayName("B-1 开始时间闭区间：now>=startAt 才算开始，startAt<=0 无开始限制")
    void seckillMetaStartsAtInclusiveBoundary() {
        SeckillMeta window = windowMeta(1000L, 0L);
        SeckillMeta noStart = windowMeta(0L, 0L);
        SeckillMeta negativeStart = windowMeta(-1L, 0L);

        assertAll(
                () -> assertFalse(window.started(999L)),
                () -> assertTrue(window.started(1000L)),
                () -> assertTrue(window.started(1001L)),
                () -> assertTrue(noStart.started(0L)),
                () -> assertTrue(negativeStart.started(0L)));
    }

    @Test
    @DisplayName("B-2 结束时间闭区间：now>=endAt 即结束，endAt<=0 无结束限制")
    void seckillMetaEndsAtInclusiveBoundary() {
        SeckillMeta window = windowMeta(0L, 2000L);
        SeckillMeta noEnd = windowMeta(0L, 0L);
        SeckillMeta negativeEnd = windowMeta(0L, -1L);

        assertAll(
                () -> assertFalse(window.ended(1999L)),
                () -> assertTrue(window.ended(2000L)),
                () -> assertTrue(window.ended(2001L)),
                () -> assertFalse(noEnd.ended(1L)),
                () -> assertFalse(negativeEnd.ended(1L)));
    }

    @Test
    @DisplayName("B-3 startAt==endAt：窗口为空，同一时刻既已开始又已结束")
    void seckillMetaEmptyWindowStartsAndEndsTogether() {
        SeckillMeta empty = windowMeta(1000L, 1000L);

        assertAll(
                () -> assertTrue(empty.started(1000L)),
                () -> assertTrue(empty.ended(1000L)));
    }

    // ------------------------------------------------------------ attempt: 前置分支

    @Test
    @DisplayName("A-1 首次读活动缓存异常：包装为 SYSTEM_ERROR 的 UNAVAILABLE，不执行 Lua")
    void attemptWrapsMetaReadFailure() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenThrow(new RuntimeException("redis down"));

        assertBizError(ResultCode.SYSTEM_ERROR, UNAVAILABLE, () -> service.attempt(context));

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("A-2 活动缓存为空：BIZ_ERROR「该券不是秒杀券或已下架」，不执行 Lua")
    void attemptRejectsNullMeta() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(null);

        assertBizError(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架", () -> service.attempt(context));

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("A-3 活动未开始：BIZ_ERROR「活动未开始」，不执行 Lua")
    void attemptRejectsNotStartedActivity() {
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(windowMeta(System.currentTimeMillis() + 60_000L, 0L));

        assertBizError(ResultCode.BIZ_ERROR, "活动未开始", () -> service.attempt(context));

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("A-4 活动已结束：BIZ_ERROR「活动已结束」，不执行 Lua（含 endAt=now-1 边界）")
    void attemptRejectsEndedActivity() {
        long now = System.currentTimeMillis();
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(windowMeta(0L, now - 60_000L), windowMeta(0L, now - 1L));

        assertBizError(ResultCode.BIZ_ERROR, "活动已结束", () -> service.attempt(context));
        assertBizError(ResultCode.BIZ_ERROR, "活动已结束", () -> service.attempt(context));

        verify(metaStore, times(2)).readMeta(TEMPLATE_ID, true);
        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("A-5 同时未开始且已结束：先报「活动未开始」")
    void attemptChecksStartBeforeEnd() {
        long now = System.currentTimeMillis();
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(windowMeta(now + 60_000L, now - 60_000L));

        assertBizError(ResultCode.BIZ_ERROR, "活动未开始", () -> service.attempt(context));

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("A-6 无时间窗：startAt=endAt=0 直接执行 Lua 并返回结果")
    void attemptRunsLuaWithoutTimeWindow() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(windowMeta(0L, 0L));
        stubLuaResult(List.<Object>of(1, 4, 1));

        SeckillPreDeductResult result = service.attempt(context);

        assertAll(
                () -> assertNotNull(result),
                () -> assertTrue(result.preDeducted()),
                () -> assertEquals(4L, result.remaining()),
                () -> assertEquals(result.now(), result.message().claimAt()));
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
    }

    // ------------------------------------------------------------ attempt: Lua 分支

    @Test
    @DisplayName("L-1 预扣成功：KEYS/ARGV 精确、消息字段与 claimAt/expireAt 正确")
    void attemptPreDeductsAndBuildsClaimMessage() {
        long endAt = System.currentTimeMillis() + 3_600_000L;
        SeckillMeta meta = activeMeta(2, 77L, 3, endAt);
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(meta);
        stubLuaResult(List.<Object>of(1, 9, 1));

        SeckillPreDeductResult result = service.attempt(context);

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), argsCaptor.capture());
        Object[] args = argsCaptor.getValue();

        SeckillClaimMessage message = result.message();
        assertAll(
                () -> assertArrayEquals(new long[]{1, 9, 1}, result.values()),
                () -> assertTrue(result.preDeducted()),
                () -> assertFalse(result.alreadyQueued()),
                () -> assertEquals(9L, result.remaining()),
                () -> assertSame(meta, result.meta()),
                () -> assertEquals(8, args.length),
                () -> assertEquals("1", args[7]),
                () -> assertEquals("42", args[0]),
                () -> assertEquals(String.valueOf(result.now()), args[1]),
                () -> assertEquals("claim-0001", args[2]),
                () -> assertEquals("9", args[3]),
                () -> assertEquals("604800000", args[4]),
                () -> assertEquals(String.valueOf(endAt), args[5]),
                () -> assertEquals("attempt-01", args[6]),
                () -> assertEquals("claim-0001", message.claimId()),
                () -> assertEquals("attempt-01", message.attemptId()),
                () -> assertEquals(USER_ID, message.userId()),
                () -> assertEquals(TEMPLATE_ID, message.templateId()),
                () -> assertEquals(result.now(), message.claimAt()),
                () -> assertEquals(message.claimAt() + TimeUnit.DAYS.toMillis(3), message.expireAt()),
                () -> assertEquals(1, message.claimCount()),
                () -> assertEquals(2, message.perUserLimit()),
                () -> assertEquals(77L, message.merchantId()),
                () -> assertEquals(new BigDecimal("100.00"), message.thresholdAmount()),
                () -> assertEquals(new BigDecimal("20.00"), message.discountAmount()),
                () -> assertEquals(3, message.validDays()));
    }

    @Test
    @DisplayName("L-1b claimTtlHours 未注入（默认 0）：TTL 下限兜到 1 小时")
    void attemptClampsZeroClaimTtlToOneHour() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResult(List.<Object>of(1, 4, 1));
        SeckillPreDeduct withoutInjectedTtl = new SeckillPreDeduct(redis, metaStore, script);

        SeckillPreDeductResult result = withoutInjectedTtl.attempt(context);

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), argsCaptor.capture());
        assertAll(
                () -> assertEquals(String.valueOf(TimeUnit.HOURS.toMillis(1)), argsCaptor.getValue()[4]),
                () -> assertEquals(result.now(), result.message().claimAt()));
    }

    @Test
    @DisplayName("L-2 endAt=0：activityExpire 取 now+7 天，而不是 0")
    void attemptFallsBackToSevenDayActivityExpire() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResult(List.<Object>of(1, 4, 1));

        SeckillPreDeductResult result = service.attempt(context);

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), argsCaptor.capture());
        assertEquals(String.valueOf(result.now() + TimeUnit.DAYS.toMillis(7)),
                argsCaptor.getValue()[5]);
        assertEquals(result.now(), result.message().claimAt());
    }

    @Test
    @DisplayName("L-3 claimId 已存在：alreadyQueued=true，不抛异常且消息仍构造")
    void attemptReportsAlreadyQueued() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResult(List.<Object>of(5, 0, 0));

        SeckillPreDeductResult result = service.attempt(context);

        assertAll(
                () -> assertTrue(result.alreadyQueued()),
                () -> assertFalse(result.preDeducted()),
                () -> assertNotNull(result.message()),
                () -> assertEquals(result.now(), result.message().claimAt()));
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
    }

    @Test
    @DisplayName("L-4 库存售罄：attempt 不抛，rejection() 抛 BIZ_ERROR「该券已抢完」")
    void attemptReportsSoldOutRejection() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResult(List.<Object>of(0, 0, 2));

        SeckillPreDeductResult result = service.attempt(context);

        assertAll(
                () -> assertFalse(result.preDeducted()),
                () -> assertEquals(0L, result.remaining()),
                () -> assertEquals(result.now(), result.message().claimAt()),
                () -> assertRejection(result.rejection(), ResultCode.BIZ_ERROR, "该券已抢完"));
    }

    @Test
    @DisplayName("L-5 超过每人限领：rejection() 消息带 meta.perUserLimit")
    void attemptReportsPerUserLimitRejection() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResult(List.<Object>of(2, 3, 2));

        SeckillPreDeductResult result = service.attempt(context);

        assertAll(
                () -> assertEquals(3L, result.remaining()),
                () -> assertEquals(result.now(), result.message().claimAt()),
                () -> assertRejection(result.rejection(), ResultCode.BIZ_ERROR, "最多领取 2 张"));
    }

    @Test
    @DisplayName("L-6 Lua 侧时间窗失败：码 3/4 分别映射为未开始/已结束")
    void attemptMapsLuaTimeWindowRejections() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResults(List.<Object>of(3, 7, 0), List.<Object>of(4, 0, 0));

        SeckillPreDeductResult notStarted = service.attempt(context);
        SeckillPreDeductResult ended = service.attempt(context);

        assertAll(
                () -> assertRejection(notStarted.rejection(), ResultCode.BIZ_ERROR, "活动未开始"),
                () -> assertRejection(ended.rejection(), ResultCode.BIZ_ERROR, "活动已结束"));
    }

    @Test
    @DisplayName("L-7 重建后 Lua 仍返回 -1：只重建一次，返回 -1 结果交调用方转 SYSTEM_ERROR")
    void attemptDoesNotRebuildTwiceWhenStillMissing() {
        SeckillMeta rebuilt = activeMeta(2, 88L, 5, 0L);
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(activeMeta(2, 77L, 3, 0L), rebuilt);
        stubLuaResults(List.<Object>of(-1, 0, 0), List.<Object>of(-1, 0, 0));

        SeckillPreDeductResult result = service.attempt(context);

        assertAll(
                () -> assertEquals(-1L, result.values()[0]),
                () -> assertFalse(result.preDeducted()),
                () -> assertRejection(result.rejection(), ResultCode.SYSTEM_ERROR, UNAVAILABLE));
        verify(redis, times(2)).execute(eq(script), anyList(), any(Object[].class));
        verify(metaStore, times(2)).readMeta(TEMPLATE_ID, true);
    }

    @Test
    @DisplayName("L-8 -1 后重建成功：用 rebuilt meta 与 retryNow 再执行一次并返回第二次结果")
    void attemptRebuildsMetaOnceAndRetriesLua() {
        long firstEndAt = System.currentTimeMillis() + 3_600_000L;
        long rebuiltEndAt = System.currentTimeMillis() + 7_200_000L;
        SeckillMeta original = activeMeta(2, 77L, 3, firstEndAt);
        SeckillMeta rebuilt = activeMeta(3, 88L, 5, rebuiltEndAt);
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(original)
                .thenAnswer(invocation -> {
                    long beforeSleep = System.currentTimeMillis();
                    Thread.sleep(10L);
                    // 等待时钟至少跨过一毫秒，避免粗粒度时钟导致两次时间戳相同
                    while (System.currentTimeMillis() <= beforeSleep) {
                        Thread.yield();
                    }
                    return rebuilt;
                });
        stubLuaResults(List.<Object>of(-1, 0, 0), List.<Object>of(1, 8, 1));

        SeckillPreDeductResult result = service.attempt(context);

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(2)).execute(eq(script), anyList(), argsCaptor.capture());
        List<Object[]> allArgs = argsCaptor.getAllValues();
        long firstTs = Long.parseLong((String) allArgs.get(0)[1]);
        long retryTs = Long.parseLong((String) allArgs.get(1)[1]);
        SeckillClaimMessage message = result.message();
        assertAll(
                () -> assertSame(rebuilt, result.meta()),
                () -> assertTrue(result.preDeducted()),
                () -> assertEquals(8L, result.remaining()),
                () -> assertEquals(String.valueOf(firstEndAt), allArgs.get(0)[5]),
                () -> assertEquals(String.valueOf(rebuiltEndAt), allArgs.get(1)[5]),
                () -> assertTrue(retryTs > firstTs, "重建后必须重新取时间戳，不能复用首次 now"),
                () -> assertEquals(retryTs, result.now()),
                () -> assertEquals(retryTs, message.claimAt()),
                () -> assertEquals(88L, message.merchantId()),
                () -> assertEquals(5, message.validDays()),
                () -> assertEquals(message.claimAt() + TimeUnit.DAYS.toMillis(5), message.expireAt()));
        verify(metaStore, times(2)).readMeta(TEMPLATE_ID, true);
    }

    @Test
    @DisplayName("L-9 -1 后重建为 null：BIZ_ERROR「该券不是秒杀券或已下架」，只执行一次 Lua")
    void attemptFailsWhenRebuiltMetaMissing() {
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(activeMeta(2, 77L, 3, 0L))
                .thenReturn(null);
        stubLuaResult(List.<Object>of(-1, 0, 0));

        assertBizError(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架", () -> service.attempt(context));

        verify(redis, times(1)).execute(eq(script), anyList(), any(Object[].class));
        verify(metaStore, times(2)).readMeta(TEMPLATE_ID, true);
    }

    @Test
    @DisplayName("L-10 -1 后重建抛异常：包装为 SYSTEM_ERROR UNAVAILABLE，与首次读取一致")
    void attemptWrapsRebuildFailure() {
        when(metaStore.readMeta(TEMPLATE_ID, true))
                .thenReturn(activeMeta(2, 77L, 3, 0L))
                .thenThrow(new RuntimeException("db down"));
        stubLuaResult(List.<Object>of(-1, 0, 0));

        assertBizError(ResultCode.SYSTEM_ERROR, UNAVAILABLE, () -> service.attempt(context));

        verify(redis, times(1)).execute(eq(script), anyList(), any(Object[].class));
    }

    @Test
    @DisplayName("L-11 Lua 返回 null 或短列表：SYSTEM_ERROR UNAVAILABLE，不重建")
    void attemptWrapsNullOrShortLuaResult() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        when(redis.execute(any(), anyList(), any(Object[].class)))
                .thenReturn((List<Object>) null)
                .thenReturn(List.<Object>of(1, 2));

        assertBizError(ResultCode.SYSTEM_ERROR, UNAVAILABLE, () -> service.attempt(context));
        assertBizError(ResultCode.SYSTEM_ERROR, UNAVAILABLE, () -> service.attempt(context));

        verify(redis, times(2)).execute(eq(script), anyList(), any(Object[].class));
        verify(metaStore, times(2)).readMeta(TEMPLATE_ID, true);
    }

    @Test
    @DisplayName("L-12 Lua 执行抛异常：包装为 SYSTEM_ERROR UNAVAILABLE，只读一次 meta")
    void attemptWrapsLuaExecutionFailure() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        when(redis.execute(any(), anyList(), any(Object[].class)))
                .thenThrow(new RuntimeException("redis down"));

        assertBizError(ResultCode.SYSTEM_ERROR, UNAVAILABLE, () -> service.attempt(context));

        verify(metaStore, times(1)).readMeta(TEMPLATE_ID, true);
    }

    @Test
    @DisplayName("L-13 返回值归一化：字符串/ null / 脏值分别转成 1、0、0")
    void attemptNormalizesRawLuaValues() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, 0L));
        stubLuaResult(Arrays.asList("1", null, "abc"));

        SeckillPreDeductResult result = service.attempt(context);

        assertAll(
                () -> assertArrayEquals(new long[]{1, 0, 0}, result.values()),
                () -> assertTrue(result.preDeducted()),
                () -> assertEquals(0, result.message().claimCount()),
                () -> assertEquals(result.now(), result.message().claimAt()));
    }

    @Test
    void preservesBucketBalanceAndDistinguishesLocalShortage() {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(windowMeta(0, 0));
        stubLuaResults(List.<Object>of(1, 9, 1, 2), List.<Object>of(6, 7, 0));
        SeckillPreDeductResult success = service.attempt(context);
        assertArrayEquals(new long[]{1, 9, 1, 2}, success.values());
        assertEquals(2, success.bucketRemaining());
        SeckillPreDeductResult shortage = service.attempt(context);
        assertTrue(shortage.needsTransfer());
        assertEquals(-1, shortage.bucketRemaining());
        assertRejection(shortage.rejection(), ResultCode.BIZ_ERROR, "库存调拨中，请稍后重试");
    }

    // ------------------------------------------------------- message expireAt 推导

    @Test
    @DisplayName("G-1 validDays=3：expireAt=claimAt+3 天，ARGV[6]=endAt")
    void messageUsesValidDaysForExpireAt() {
        long endAt = System.currentTimeMillis() + 3_600_000L;
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, 3, endAt));
        stubLuaResult(List.<Object>of(1, 5, 2));

        SeckillPreDeductResult result = service.attempt(context);

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), argsCaptor.capture());
        SeckillClaimMessage message = result.message();
        assertAll(
                () -> assertEquals(message.claimAt() + TimeUnit.DAYS.toMillis(3), message.expireAt()),
                () -> assertEquals(result.now(), message.claimAt()),
                () -> assertEquals(3, message.validDays()),
                () -> assertEquals(2, message.claimCount()),
                () -> assertEquals(String.valueOf(endAt), argsCaptor.getValue()[5]));
    }

    @Test
    @DisplayName("G-2 validDays=0：expireAt 与消息 validDays 都兜到 1 天")
    void messageClampsZeroValidDaysToSameFloor() {
        assertExpireAtUsesOneDayFloor(0);
    }

    @Test
    @DisplayName("G-3 validDays=-2：expireAt 与消息 validDays 都兜到 1 天")
    void messageClampsNegativeValidDaysToSameFloor() {
        assertExpireAtUsesOneDayFloor(-2);
    }

    // ---------------------------------------------------------------- helpers

    private void assertExpireAtUsesOneDayFloor(int validDays) {
        when(metaStore.readMeta(TEMPLATE_ID, true)).thenReturn(activeMeta(2, 77L, validDays, 0L));
        stubLuaResult(List.<Object>of(1, 5, 1));

        SeckillPreDeductResult result = service.attempt(context);

        SeckillClaimMessage message = result.message();
        assertAll(
                () -> assertEquals(message.claimAt() + TimeUnit.DAYS.toMillis(1), message.expireAt()),
                () -> assertEquals(result.now(), message.claimAt()),
                () -> assertEquals(1, message.validDays(), "消息 validDays 必须与 expireAt 用同一份下限"));
    }

    private void stubLuaResult(List<Object> values) {
        when(redis.execute(any(), anyList(), any(Object[].class))).thenReturn(values);
    }

    private void stubLuaResults(List<Object> first, List<Object> second) {
        when(redis.execute(any(), anyList(), any(Object[].class))).thenReturn(first, second);
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static void assertRejection(BizException thrown, ResultCode code, String message) {
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
    }

    private static SeckillMeta windowMeta(long startAt, long endAt) {
        return new SeckillMeta(TEMPLATE_ID, 10L, startAt, endAt, 10, 2, 77L,
                new BigDecimal("100.00"), new BigDecimal("20.00"), 3);
    }

    private static SeckillMeta activeMeta(int perUserLimit, Long merchantId, int validDays, long endAt) {
        return new SeckillMeta(TEMPLATE_ID, 10L, 0L, endAt, 10, perUserLimit, merchantId,
                new BigDecimal("100.00"), new BigDecimal("20.00"), validDays);
    }
}
