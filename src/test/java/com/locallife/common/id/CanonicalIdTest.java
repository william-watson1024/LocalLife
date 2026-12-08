package com.locallife.common.id;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部 ID 归一化样例：同一个 requestId 只能有一个 Redis key、一个 MySQL 键。
 * <p>
 * 大小写、首尾空格、非法字符都是跨存储一致性的一部分，不能靠调用方自觉。
 */
class CanonicalIdTest {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "AbCdEf12, abcdef12",
            "'  ABCDEF12  ', abcdef12",
            "abcd-ef12, abcd-ef12",
            "abcd_ef12, abcd_ef12",
            "00000000, 00000000",
            "ABCDEFGH, abcdefgh"
    })
    void normalizesToLowerCaseAscii(String raw, String expected) {
        assertEquals(expected, CanonicalId.of(raw).value());
    }

    @Test
    void acceptsLengthBoundaries() {
        assertEquals("a".repeat(8), CanonicalId.of("A".repeat(8)).value());
        assertEquals("a".repeat(64), CanonicalId.of("A".repeat(64)).value());
    }

    @ParameterizedTest(name = "拒绝非法 ID：{0}")
    @ValueSource(strings = {
            "abcdef1",       // 7 位，太短
            "abcd ef12",     // 中间有空格
            "abcd.ef12",     // 点号不在允许字符里
            "中文abcdef",     // 非 ASCII
            "abcdefgh!"      // 感叹号不在允许字符里
    })
    void rejectsMalformedId(String raw) {
        assertThrows(IllegalArgumentException.class, () -> CanonicalId.of(raw));
    }

    @Test
    void rejectsTooLongId() {
        assertThrows(IllegalArgumentException.class, () -> CanonicalId.of("a".repeat(65)));
    }

    @Test
    void rejectsEmptyAndNull() {
        assertThrows(IllegalArgumentException.class, () -> CanonicalId.of(""));
        assertThrows(IllegalArgumentException.class, () -> CanonicalId.of(null));
    }

    @Test
    @DisplayName("构造器只收已归一化的值，调用方必须走 of()")
    void constructorRequiresNormalizedInput() {
        assertThrows(IllegalArgumentException.class, () -> new CanonicalId("ABCDEF12"));
    }

    @Test
    void optionalTreatsNullAndBlankAsAbsent() {
        assertNull(CanonicalId.optional(null));
        assertNull(CanonicalId.optional("   "));
        assertEquals("abcdef12", CanonicalId.optional(" ABCDEF12 ").value());
    }

    @Test
    void generateProducesUuidShapedId() {
        CanonicalId id = CanonicalId.generate();
        assertEquals(36, id.value().length());
        assertTrue(id.value().matches("^[a-z0-9-]{36}$"));
        assertEquals(id, CanonicalId.of(id.value()));
    }

    @Test
    void sameIdDifferentCaseIsEqual() {
        assertEquals(CanonicalId.of("ABCDEF12"), CanonicalId.of("abcdef12"));
        assertEquals(CanonicalId.of("ABCDEF12").hashCode(), CanonicalId.of("abcdef12").hashCode());
    }

    @Test
    void toStringReturnsNormalizedValue() {
        assertEquals("abcdef12", CanonicalId.of("ABCDEF12").toString());
    }
}
