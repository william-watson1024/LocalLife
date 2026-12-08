package com.locallife.coupon.task;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 失败明细游标样例：Base64URL 编码 {@code rowNo:id}，坏游标统一转参数错误。
 * <p>
 * 游标被前端截断、URL 转义或换任务后继续使用都会走到这里，不能把异常漏成 500。
 */
class CouponTaskFailCursorTest {

    private static String base64Url(String raw) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void roundTripKeepsRowNoAndId() {
        CouponTaskFailCursor decoded = CouponTaskFailCursor.decode(new CouponTaskFailCursor(12, 345_678L).encode());
        assertEquals(12, decoded.rowNo());
        assertEquals(345_678L, decoded.id());
    }

    @Test
    @DisplayName("null 和空白表示第一页，不报错")
    void nullAndBlankMeanFirstPage() {
        assertNull(CouponTaskFailCursor.decode(null));
        assertNull(CouponTaskFailCursor.decode("   "));
    }

    @Test
    @DisplayName("编码用 URL 安全字符且不带 padding，避免 URL 转义")
    void encodedWithUrlSafeAlphabetWithoutPadding() {
        String encoded = new CouponTaskFailCursor(7, 99L).encode();
        assertFalse(encoded.contains("="));
        assertFalse(encoded.contains("+"));
        assertFalse(encoded.contains("/"));
        assertEquals("7:99", new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
    }

    @ParameterizedTest(name = "非法 Base64：{0}")
    @ValueSource(strings = {"not-base64!"})
    void malformedBase64Rejected(String raw) {
        BizException e = assertThrows(BizException.class, () -> CouponTaskFailCursor.decode(raw));
        assertEquals("分页游标无效", e.getMessage());
    }

    @ParameterizedTest(name = "坏内容：{0}")
    @ValueSource(strings = {
            "abc",     // 没有分隔符
            ":5",      // 缺 rowNo
            "1:",      // 缺 id
            "0:5",     // rowNo 必须 >= 1
            "1:-2",    // id 必须 > 0
            "x:y"      // 不是数字
    })
    void invalidPayloadRejected(String payload) {
        BizException e = assertThrows(BizException.class,
                () -> CouponTaskFailCursor.decode(base64Url(payload)));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), e.getCode());
        assertEquals("分页游标无效", e.getMessage());
    }
}
