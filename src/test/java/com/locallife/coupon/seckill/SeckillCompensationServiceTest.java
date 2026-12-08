package com.locallife.coupon.seckill;

import com.locallife.coupon.entity.CouponClaim;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 秒杀补偿服务的纯单元测试：终态收尾（成功只刷缓存 / 失败先回补再置失败）、补偿脚本的 key/arg、
 * stockMode 判定方向与「观察到的别名键」清理。
 * <p>
 * 本类不碰 DB、不抛业务异常，可观测面只有三处：{@code redis.execute} 的入参、{@code SeckillClaimStore}
 * 的五个方法调用、以及异常是否原样上抛。真实 Lua 效果需要 Redis，这里只锁 Java 侧契约。
 * {@code claimTtlHours} 必须显式注入，否则 0 会让 ARGV[7] 假通过。
 */
class SeckillCompensationServiceTest {

    private static final Long TEMPLATE_ID = 9L;
    private static final Long USER_ID = 7L;
    private static final String CLAIM_ID = "C1";
    private static final String ATTEMPT_ID = "A1";
    private static final List<String> EXPECTED_KEYS = List.of(
            "seckill:coupon:9",
            "seckill:coupon:9:users",
            "seckill:claim:C1",
            "seckill:coupon:9:pending",
            "seckill:attempt:A1");

    private StringRedisTemplate redis;
    private SeckillClaimStore claimStore;
    private RedisScript<Long> script;
    private SeckillCompensationService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        claimStore = mock(SeckillClaimStore.class);
        script = mock(RedisScript.class);
        service = new SeckillCompensationService(redis, claimStore, script);
        ReflectionTestUtils.setField(service, "claimTtlHours", 168L);
    }

    // ------------------------------------------------------------ finishClaim

    @Test
    @DisplayName("F-1 SUCCESS 终态：只 markSuccess，不回补、不清理、不碰 Redis")
    void successOnlyRefreshesClaimCache() {
        CouponClaim claim = claim(CouponClaim.SUCCESS, null);

        service.finishClaim(claim, CLAIM_ID, ATTEMPT_ID);

        verify(claimStore, times(1)).markSuccess(claim);
        verify(claimStore, never()).markFailed(any());
        verifyNoInteractions(redis);
        verify(claimStore, never()).removePending(any(), any());
        verify(claimStore, never()).deleteAttempt(any());
        verify(claimStore, never()).discardClaim(any());
    }

    @Test
    @DisplayName("F-2 FAILED 终态：先 redis.execute 回补，再 markFailed")
    void failedCompensatesBeforeMarkingFailed() {
        CouponClaim claim = claim(CouponClaim.FAILED, "LIMIT_REACHED");

        service.finishClaim(claim, CLAIM_ID, ATTEMPT_ID);

        InOrder order = inOrder(redis, claimStore);
        order.verify(redis).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
        order.verify(claimStore).markFailed(claim);
        verify(claimStore, never()).markSuccess(any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, 3})
    @DisplayName("F-3 非 1 状态一律按失败：status=null/0/3 都补偿并 markFailed")
    void nonSuccessStatusIsTreatedAsFailure(Integer status) {
        CouponClaim claim = claim(status, "TIMEOUT");

        service.finishClaim(claim, CLAIM_ID, ATTEMPT_ID);

        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
        verify(claimStore, times(1)).markFailed(claim);
        verify(claimStore, never()).markSuccess(any());
    }

    @Test
    @DisplayName("F-4 failReason 为 null：ARGV[5] 归一为 FAILED、ARGV[6]=increment")
    void nullFailReasonFallsBackToFailed() {
        service.finishClaim(claim(CouponClaim.FAILED, null), CLAIM_ID, ATTEMPT_ID);

        Object[] args = captureArgs(EXPECTED_KEYS);
        assertEquals("FAILED", args[4]);
        assertEquals("increment", args[5]);
    }

    @ParameterizedTest(name = "failReason={0}")
    @ValueSource(strings = {"SOLD_OUT", "ENDED"})
    @DisplayName("F-5 售罄类原因：ARGV[5] 原样、ARGV[6]=zero")
    void soldOutReasonsUseZeroStockMode(String failReason) {
        service.finishClaim(claim(CouponClaim.FAILED, failReason), CLAIM_ID, ATTEMPT_ID);

        Object[] args = captureArgs(EXPECTED_KEYS);
        assertEquals(failReason, args[4]);
        assertEquals("zero", args[5]);
    }

    @ParameterizedTest(name = "failReason={0}")
    @ValueSource(strings = {"TIMEOUT", "LIMIT_REACHED"})
    @DisplayName("F-6 超时/超领类原因：ARGV[5] 原样、ARGV[6]=increment")
    void otherFailReasonsUseIncrementStockMode(String failReason) {
        service.finishClaim(claim(CouponClaim.FAILED, failReason), CLAIM_ID, ATTEMPT_ID);

        Object[] args = captureArgs(EXPECTED_KEYS);
        assertEquals(failReason, args[4]);
        assertEquals("increment", args[5]);
    }

    @ParameterizedTest(name = "attemptId={0}")
    @MethodSource("blankAttemptIds")
    @DisplayName("F-7 attemptId 为 null/空白：补偿回退用 claimId 作为 attempt 键与 ARGV[2]")
    void blankAttemptIdFallsBackToClaimId(String attemptId) {
        CouponClaim claim = claim(CouponClaim.FAILED, "TIMEOUT");
        claim.setAttemptId(attemptId);
        List<String> expectedKeys = List.of(
                "seckill:coupon:9",
                "seckill:coupon:9:users",
                "seckill:claim:C1",
                "seckill:coupon:9:pending",
                "seckill:attempt:C1");

        service.finishClaim(claim, CLAIM_ID, CLAIM_ID);

        Object[] args = captureArgs(expectedKeys);
        assertEquals("C1", args[1], "ARGV[2] 应为 claimId");
        assertEquals("C1", args[2]);
    }

    @Test
    @DisplayName("F-8 单参重载：观察值取权威行自身，不触发任何清理")
    void singleArgumentOverloadSkipsCleanup() {
        CouponClaim claim = claim(CouponClaim.SUCCESS, null);

        service.finishClaim(claim);

        verify(claimStore, times(1)).markSuccess(claim);
        verifyNoInteractions(redis);
        verify(claimStore, never()).discardClaim(any());
        verify(claimStore, never()).removePending(any(), any());
    }

    // ------------------------------------------------------- compensateAttempt

    @ParameterizedTest(name = "case={0}")
    @MethodSource("missingRequiredFields")
    @DisplayName("A-1 必填缺失：静默 return，不调 Redis 不抛异常")
    void compensateAttemptSkipsWhenRequiredFieldMissing(SeckillAttemptCompensation compensation) {
        service.compensateAttempt(compensation);

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("A-2 五个 KEY 精确：coupon/users/claim/pending/attempt 原始串")
    void compensateAttemptUsesExactKeys() {
        service.compensateAttempt(new SeckillAttemptCompensation(ATTEMPT_ID, CLAIM_ID, USER_ID, TEMPLATE_ID,
                "TIMEOUT", "increment"));

        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
    }

    @Test
    @DisplayName("A-3 七个 ARGV 精确：userId/attemptId/claimId/templateId/reason/stockMode/TTL毫秒")
    void compensateAttemptUsesExactArgs() {
        service.compensateAttempt(new SeckillAttemptCompensation(ATTEMPT_ID, CLAIM_ID, USER_ID, TEMPLATE_ID,
                "TIMEOUT", "increment"));

        assertArrayEquals(new Object[]{"7", "A1", "C1", "9", "TIMEOUT", "increment", "604800000"},
                captureArgs(EXPECTED_KEYS));
    }

    @Test
    @DisplayName("A-4 TTL 来自配置：claimTtlHours=1 时 ARGV[7]=3600000（不是硬编码 168）")
    void compensateAttemptReadsTtlFromConfig() {
        ReflectionTestUtils.setField(service, "claimTtlHours", 1L);

        service.compensateAttempt(new SeckillAttemptCompensation(ATTEMPT_ID, CLAIM_ID, USER_ID, TEMPLATE_ID,
                "TIMEOUT", "increment"));

        assertEquals("3600000", captureArgs(EXPECTED_KEYS)[6]);
    }

    @Test
    @DisplayName("A-5 reason 为 null 原样传：ARGV[5]=null、ARGV[6]=zero（本类不兜底）")
    void compensateAttemptPassesNullReasonThrough() {
        service.compensateAttempt(new SeckillAttemptCompensation(ATTEMPT_ID, CLAIM_ID, USER_ID, TEMPLATE_ID,
                null, "zero"));

        Object[] args = captureArgs(EXPECTED_KEYS);
        assertNull(args[4]);
        assertEquals("zero", args[5]);
    }

    // --------------------------------------------------------------- stockMode

    @ParameterizedTest(name = "reason={0}")
    @ValueSource(strings = {"SOLD_OUT", "ENDED", "OFF_SHELF", "NOT_STARTED", "INVALID"})
    @DisplayName("M-1 stockMode 售罄类 5 个原因：zero（不再加库存）")
    void stockModeZeroForSoldOutReasons(String reason) {
        assertEquals("zero", SeckillCompensationService.stockMode(reason));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {""})
    @DisplayName("M-2 stockMode 空值：null/空串都走 increment 默认分支")
    void stockModeIncrementsForBlankReason(String reason) {
        assertEquals("increment", SeckillCompensationService.stockMode(reason));
    }

    @ParameterizedTest(name = "reason={0}")
    @ValueSource(strings = {"LIMIT_REACHED", "TIMEOUT", "DUPLICATE", "FAILED", "UNKNOWN_X"})
    @DisplayName("M-3 stockMode 其它原因：全部 increment（默认方向锁死）")
    void stockModeIncrementsForOtherReasons(String reason) {
        assertEquals("increment", SeckillCompensationService.stockMode(reason));
    }

    @ParameterizedTest(name = "reason={0}")
    @ValueSource(strings = {"sold_out", " SOLD_OUT", "SOLD_OUT "})
    @DisplayName("M-4 stockMode 严格相等：大小写/首尾空白都不归一，落到 increment")
    void stockModeRequiresExactMatch(String reason) {
        assertEquals("increment", SeckillCompensationService.stockMode(reason));
    }

    // --------------------------------------------------------- 观察到的别名键清理

    @Test
    @DisplayName("D-1 observed attempt 与 DB 不同：额外清理该 attempt 的 pending 与 attempt key")
    void clearsObservedAttemptWhenDifferent() {
        service.finishClaim(claim(CouponClaim.SUCCESS, null), CLAIM_ID, "A2");

        verify(claimStore, times(1)).removePending(TEMPLATE_ID, "A2");
        verify(claimStore, times(1)).deleteAttempt("A2");
        verify(claimStore, never()).discardClaim(any());
    }

    @Test
    @DisplayName("D-2 observed attempt 与 DB 相同：不产生任何额外清理")
    void skipsCleanupWhenObservedAttemptMatches() {
        service.finishClaim(claim(CouponClaim.SUCCESS, null), CLAIM_ID, ATTEMPT_ID);

        verify(claimStore, never()).removePending(any(), any());
        verify(claimStore, never()).deleteAttempt(any());
        verify(claimStore, never()).discardClaim(any());
    }

    @Test
    @DisplayName("D-3 observed claimId 不同且无 observed attempt：清 pending + discardClaim 别名")
    void clearsObservedClaimWhenDifferent() {
        service.finishClaim(claim(CouponClaim.SUCCESS, null), "C-OLD", null);

        verify(claimStore, times(1)).removePending(TEMPLATE_ID, "C-OLD");
        verify(claimStore, times(1)).discardClaim("C-OLD");
        verify(claimStore, never()).deleteAttempt(any());
    }

    @Test
    @DisplayName("D-4 observed claimId 与 DB 相同：不 discardClaim，pending 只按 observedClaimId 清")
    void skipsDiscardWhenObservedClaimMatches() {
        service.finishClaim(claim(CouponClaim.SUCCESS, null), CLAIM_ID, null);

        verify(claimStore, never()).discardClaim(any());
        verify(claimStore, times(1)).removePending(TEMPLATE_ID, CLAIM_ID);
        verify(claimStore, never()).removePending(TEMPLATE_ID, ATTEMPT_ID);
        verify(claimStore, never()).deleteAttempt(any());
    }

    @Test
    @DisplayName("D-5 两个 observed 都为 null：不做任何清理，主流程照常")
    void skipsCleanupWhenNothingObserved() {
        CouponClaim claim = claim(CouponClaim.SUCCESS, null);

        service.finishClaim(claim, null, null);

        verify(claimStore, times(1)).markSuccess(claim);
        verify(claimStore, never()).removePending(any(), any());
        verify(claimStore, never()).deleteAttempt(any());
        verify(claimStore, never()).discardClaim(any());
    }

    @Test
    @DisplayName("D-6 claimId 大小写别名：equals 区分大小写，\"c1\" 仍被 discard 并告警")
    void caseSensitiveAliasIsStillDiscarded() {
        service.finishClaim(claim(CouponClaim.SUCCESS, null), "c1", null);

        verify(claimStore, times(1)).discardClaim("c1");
        verify(claimStore, never()).discardClaim(CLAIM_ID);
    }

    // ------------------------------------------------------- 幂等 / 顺序 / 异常

    @Test
    @DisplayName("E-1 成功分支绝不回补：observed 不同也不调 redis.execute，但清理照做")
    void successNeverCompensates() {
        service.finishClaim(claim(CouponClaim.SUCCESS, "SOLD_OUT"), CLAIM_ID, "A2");

        verifyNoInteractions(redis);
        verify(claimStore, times(1)).removePending(TEMPLATE_ID, "A2");
        verify(claimStore, times(1)).deleteAttempt("A2");
    }

    @Test
    @DisplayName("E-2 重复调用无本地幂等：同一 FAILED claim 两次 → execute 与 markFailed 各 2 次")
    void repeatedCallDoesCompensateAgain() {
        CouponClaim claim = claim(CouponClaim.FAILED, "TIMEOUT");

        service.finishClaim(claim, CLAIM_ID, ATTEMPT_ID);
        service.finishClaim(claim, CLAIM_ID, ATTEMPT_ID);

        verify(redis, times(2)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
        verify(claimStore, times(2)).markFailed(claim);
    }

    @Test
    @DisplayName("E-3 补偿异常中止后续：异常原样上抛，markFailed 与清理都不执行")
    void redisFailureAbortsRemainingSteps() {
        RuntimeException failure = new RuntimeException("redis down");
        when(redis.execute(any(), anyList(), any(Object[].class))).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.finishClaim(claim(CouponClaim.FAILED, "TIMEOUT"), CLAIM_ID, "A2"));

        assertEquals(failure, thrown);
        verify(claimStore, never()).markFailed(any());
        verify(claimStore, never()).removePending(any(), any());
        verify(claimStore, never()).deleteAttempt(any());
        verify(claimStore, never()).discardClaim(any());
    }

    @Test
    @DisplayName("E-4 脚本返回 0 不重试：不抛异常、execute 仅 1 次，仍 markFailed 并清理")
    void zeroScriptResultIsIgnored() {
        when(redis.execute(any(), anyList(), any(Object[].class))).thenReturn(0L);

        service.finishClaim(claim(CouponClaim.FAILED, "TIMEOUT"), CLAIM_ID, "A2");

        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
        verify(claimStore, times(1)).markFailed(any());
        verify(claimStore, times(1)).removePending(TEMPLATE_ID, "A2");
        verify(claimStore, times(1)).deleteAttempt("A2");
    }

    @Test
    @DisplayName("E-5 markFailed 抛异常：异常上抛且清理 0 次（清理在 markFailed 之后）")
    void markFailedFailureAbortsCleanup() {
        IllegalStateException failure = new IllegalStateException("store down");
        doThrow(failure).when(claimStore).markFailed(any());

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.finishClaim(claim(CouponClaim.FAILED, "TIMEOUT"), CLAIM_ID, "A2"));

        assertEquals(failure, thrown);
        verify(redis, times(1)).execute(eq(script), eq(EXPECTED_KEYS), any(Object[].class));
        verify(claimStore, never()).removePending(any(), any());
        verify(claimStore, never()).deleteAttempt(any());
        verify(claimStore, never()).discardClaim(any());
    }

    // ---------------------------------------------------------------- helpers

    private Object[] captureArgs(List<String> expectedKeys) {
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redis, times(1)).execute(eq(script), eq(expectedKeys), argsCaptor.capture());
        return argsCaptor.getValue();
    }

    private static CouponClaim claim(Integer status, String failReason) {
        CouponClaim claim = new CouponClaim();
        claim.setId(1L);
        claim.setClaimId(CLAIM_ID);
        claim.setAttemptId(ATTEMPT_ID);
        claim.setUserId(USER_ID);
        claim.setTemplateId(TEMPLATE_ID);
        claim.setUserCouponId(100L);
        claim.setClaimCount(1);
        claim.setStatus(status);
        claim.setFailReason(failReason);
        return claim;
    }

    private static Stream<Arguments> blankAttemptIds() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("  "));
    }

    private static Stream<Arguments> missingRequiredFields() {
        return Stream.of(
                Arguments.of(new SeckillAttemptCompensation(null, CLAIM_ID, USER_ID, TEMPLATE_ID, "TIMEOUT",
                        "increment")),
                Arguments.of(new SeckillAttemptCompensation(ATTEMPT_ID, null, USER_ID, TEMPLATE_ID, "TIMEOUT",
                        "increment")),
                Arguments.of(new SeckillAttemptCompensation(ATTEMPT_ID, CLAIM_ID, null, TEMPLATE_ID, "TIMEOUT",
                        "increment")),
                Arguments.of(new SeckillAttemptCompensation(ATTEMPT_ID, CLAIM_ID, USER_ID, null, "TIMEOUT",
                        "increment")));
    }
}
