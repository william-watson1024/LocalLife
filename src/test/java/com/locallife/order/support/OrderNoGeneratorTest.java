package com.locallife.order.support;

import com.locallife.common.shard.ShardRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 订单号样例：日期前缀 + 雪花 + 逻辑分片号，总长 31 位。
 * <p>
 * 单号是支付回调、退款、关单唯一的分片线索，尾部 4 位必须能被 {@link ShardRule} 还原。
 */
class OrderNoGeneratorTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final OrderNoGenerator generator = new OrderNoGenerator();

    @Test
    @DisplayName("31 位纯数字，前缀是下单当天")
    void generates31DigitNumericWithTodayPrefix() {
        String orderNo = generator.next(42L);
        assertEquals(31, orderNo.length());
        assertTrue(orderNo.chars().allMatch(Character::isDigit));
        assertEquals(LocalDate.now().format(DAY), orderNo.substring(0, 8));
    }

    @ParameterizedTest(name = "user_id={0} 的尾号是分片基因")
    @ValueSource(longs = {0, 1, 63, 64, 1023, 1024, 1025, 99_999})
    void tailIsShardGene(Long userId) {
        String orderNo = generator.next(userId);
        int expectedShard = (int) Math.floorMod(userId, 1024L);
        assertEquals(String.format(Locale.ROOT, "%04d", expectedShard), orderNo.substring(27));
        assertTrue(ShardRule.hasOrderNoGene(orderNo), "生成的单号必须能被分片规则识别");
        assertEquals(ShardRule.physicalShard(expectedShard), ShardRule.physicalShardOfOrderNo(orderNo));
    }

    @Test
    @DisplayName("没有 user_id 的单号落到 0 号片，而不是抛异常")
    void nullUserFallsBackToShardZero() {
        assertEquals("0000", generator.next(null).substring(27));
    }

    @Test
    void idsAreUniqueAcrossCalls() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            assertTrue(seen.add(generator.next(7L)), "雪花 ID 不能重复");
        }
    }
}
