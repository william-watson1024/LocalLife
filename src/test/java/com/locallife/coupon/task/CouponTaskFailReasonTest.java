package com.locallife.coupon.task;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 失败原因枚举样例：code 必须与 CouponTaskFail 常量对得上，文案不能空。
 * <p>
 * 运营按 code 导表、按文案解释；两边改不同步，线上就会出现「未知失败」。
 */
class CouponTaskFailReasonTest {

    private static final Set<String> KNOWN_CODES = Set.of(
            CouponTaskFail.INVALID_USER_ID,
            CouponTaskFail.USER_NOT_FOUND,
            CouponTaskFail.USER_DISABLED,
            CouponTaskFail.LIMIT_REACHED,
            CouponTaskFail.SOLD_OUT,
            CouponTaskFail.TEMPLATE_OFF_SHELF,
            CouponTaskFail.TASK_CANCELLED,
            CouponTaskFail.SYSTEM_ERROR);

    @Test
    void everyReasonBindsKnownCodeAndNonBlankText() {
        for (CouponTaskFailReason reason : CouponTaskFailReason.values()) {
            assertNotNull(reason.code(), reason + " 缺 code");
            assertTrue(KNOWN_CODES.contains(reason.code()), reason + " 的 code 未登记: " + reason.code());
            assertFalse(reason.reason().isBlank(), reason + " 缺文案");
        }
    }

    @Test
    @DisplayName("同一个 code 不能对应两个原因，导表时才不会串行")
    void codesAreUnique() {
        Set<String> codes = Arrays.stream(CouponTaskFailReason.values())
                .map(CouponTaskFailReason::code)
                .collect(Collectors.toSet());
        assertEquals(CouponTaskFailReason.values().length, codes.size());
    }

    @Test
    void documentedMappingsStayStable() {
        assertEquals(CouponTaskFail.SYSTEM_ERROR, CouponTaskFailReason.INSERT_FAILED.code());
        assertEquals("入库失败", CouponTaskFailReason.INSERT_FAILED.reason());
        assertEquals(CouponTaskFail.SOLD_OUT, CouponTaskFailReason.SOLD_OUT.code());
        assertEquals("优惠券已发完", CouponTaskFailReason.SOLD_OUT.reason());
        assertEquals(CouponTaskFail.USER_NOT_FOUND, CouponTaskFailReason.USER_NOT_FOUND.code());
        assertEquals(CouponTaskFail.USER_DISABLED, CouponTaskFailReason.USER_DISABLED.code());
        assertEquals(CouponTaskFail.LIMIT_REACHED, CouponTaskFailReason.LIMIT_REACHED.code());
    }
}
