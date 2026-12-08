package com.locallife.coupon.seckill;

import com.locallife.common.id.CanonicalId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 秒杀 Redis key 样例：模板维度 key 带模板 id，claim/attempt 用归一化后的 ID。
 * <p>
 * key 拼错不会报错，线上表现只会是「库存对不上」或「重复预扣」，靠对账才看得出来。
 */
class SeckillKeysTest {

    @Test
    void templateScopedKeys() {
        assertEquals("seckill:coupon:5", SeckillKeys.coupon(5L));
        assertEquals("seckill:coupon:5:users", SeckillKeys.users(5L));
        assertEquals("seckill:coupon:5:pending", SeckillKeys.pending(5L));
    }

    @Test
    @DisplayName("claim/attempt 的 key 必须是归一化后的小写，和 MySQL 大小写不敏感保持一致")
    void claimKeyUsesNormalizedId() {
        CanonicalId id = CanonicalId.of("ABCDEF12");
        assertEquals("seckill:claim:abcdef12", SeckillKeys.claim(id));
        assertEquals("seckill:attempt:abcdef12", SeckillKeys.attempt(id));
    }

    @Test
    @DisplayName("清理历史 key 时才用原样字符串，新 key 不允许走这个方法")
    void rawKeysKeepOriginalText() {
        assertEquals("seckill:claim:ABC", SeckillKeys.claimRaw("ABC"));
        assertEquals("seckill:attempt:ABC", SeckillKeys.attemptRaw("ABC"));
    }

    @Test
    void differentTemplatesNeverCollide() {
        assertNotEquals(SeckillKeys.coupon(1L), SeckillKeys.coupon(11L));
        assertNotEquals(SeckillKeys.users(1L), SeckillKeys.claimRaw("1:users"));
    }
}
