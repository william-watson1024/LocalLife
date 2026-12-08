package com.locallife.common.shard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分片契约样例：逻辑片 → 物理片 → 库表名，以及订单号尾部的分片基因。
 * <p>
 * 写单、支付回调、退款、超时关单四条链路都靠这套规则路由，
 * 算错一位就会读写到别的库，且不会报错、只会在对账时暴露。
 */
class ShardRuleTest {

    private static final String DAY = "20261208";
    private static final String SNOWFLAKE = "1234567890123456789";

    private static String orderNo(String tail) {
        return DAY + SNOWFLAKE + tail;
    }

    @ParameterizedTest(name = "user_id={0} → 逻辑片 {1}")
    @CsvSource({
            "0, 0",
            "1, 1",
            "1023, 1023",
            "1024, 0",
            "1025, 1",
            "2047, 1023",
            "-1, 1023",
            "-1024, 0"
    })
    void logicalShardIsFloorMod(long userId, int expected) {
        assertEquals(expected, ShardRule.logicalShard(userId));
    }

    @ParameterizedTest(name = "逻辑片 {0} → 物理片 {1}")
    @CsvSource({
            "0, 0",
            "63, 63",
            "64, 0",
            "100, 36",
            "1023, 63"
    })
    void physicalShardIsLogicalModulo64(int logicalShard, int expected) {
        assertEquals(expected, ShardRule.physicalShard(logicalShard));
    }

    @ParameterizedTest(name = "物理片 {0} → {1}")
    @CsvSource({
            "0, ds0",
            "31, ds0",
            "32, ds1",   // 32 是库的分界，不是表的
            "63, ds1"
    })
    void dataSourceNameSplitsEvery32Shards(int physicalShard, String expected) {
        assertEquals(expected, ShardRule.dataSourceName(physicalShard));
    }

    @ParameterizedTest(name = "{0} @ 物理片 {1} → {2}")
    @CsvSource({
            "orders, 0, orders_0",
            "orders, 31, orders_31",
            "orders, 32, orders_0",    // 表号在库内从 0 重新数
            "orders, 63, orders_31"
    })
    void tableNameCountsFromZeroInsideSchema(String logicTable, int physicalShard, String expected) {
        assertEquals(expected, ShardRule.tableName(logicTable, physicalShard));
    }

    @Test
    @DisplayName("31 位纯数字、尾号在逻辑片范围内，才算带基因的订单号")
    void acceptsOrderNoWithValidGene() {
        assertTrue(ShardRule.hasOrderNoGene(orderNo("0001")));
        assertTrue(ShardRule.hasOrderNoGene(orderNo("1023")));
        assertTrue(ShardRule.hasOrderNoGene(orderNo("0000")));
    }

    @ParameterizedTest(name = "拒绝非法单号：{0}")
    @ValueSource(strings = {
            "202612081234567890123456789012",      // 30 位
            "20261208123456789012345678901234",    // 32 位
            "2026120812345678901234567890123A",    // 非数字
            "20261208123456789012345678901024"     // 尾号 1024 超出逻辑片范围
    })
    void rejectsOrderNoWithoutValidGene(String candidate) {
        assertFalse(ShardRule.hasOrderNoGene(candidate));
    }

    @Test
    void nullOrderNoHasNoGene() {
        assertFalse(ShardRule.hasOrderNoGene(null));
    }

    @Test
    @DisplayName("从尾号 4 位还原物理片：尾号是逻辑片，物理片 = 逻辑片 % 64")
    void restoresPhysicalShardFromTail() {
        assertEquals(63, ShardRule.physicalShardOfOrderNo(orderNo("1023")));
        assertEquals(0, ShardRule.physicalShardOfOrderNo(orderNo("0064")));
        assertEquals(1, ShardRule.physicalShardOfOrderNo(orderNo("0001")));
    }

    @Test
    void rejectsOrderNoTooShort() {
        assertThrows(IllegalArgumentException.class, () -> ShardRule.physicalShardOfOrderNo("123"));
        assertThrows(IllegalArgumentException.class, () -> ShardRule.physicalShardOfOrderNo(null));
    }

    @Test
    void rejectsNonNumericGene() {
        assertThrows(IllegalArgumentException.class, () -> ShardRule.physicalShardOfOrderNo("2026ABCD"));
    }

    @Test
    @DisplayName("前 4096 个 user_id 都落在合法分片区间内")
    void everyUserIdMapsIntoShardRange() {
        for (long userId = 0; userId < 4096; userId++) {
            int logical = ShardRule.logicalShard(userId);
            assertTrue(logical >= 0 && logical < ShardRule.LOGICAL_SHARDS, "逻辑片越界: " + userId);
            int physical = ShardRule.physicalShard(logical);
            assertTrue(physical >= 0 && physical < ShardRule.PHYSICAL_SHARDS, "物理片越界: " + userId);
        }
    }
}
