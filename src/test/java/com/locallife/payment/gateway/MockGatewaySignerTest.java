package com.locallife.payment.gateway;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回调验签样例：签名稳定、头名大小写不敏感、过期与篡改都被拒。
 * <p>
 * 这是 Mock 渠道唯一的安全边界，放过去就等于谁都能伪造「支付成功」。
 */
class MockGatewaySignerTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef0123456789";
    private static final String BODY =
            "{\"orderNo\":\"2026120812345678901234567890001\",\"amount\":\"12.34\"}";

    private final MockGatewaySigner signer = new MockGatewaySigner(SECRET, 300);

    private static Map<String, String> headers(String timestamp, String signature) {
        Map<String, String> headers = new HashMap<>();
        headers.put(MockGatewaySigner.HEADER_TIMESTAMP, timestamp);
        headers.put(MockGatewaySigner.HEADER_SIGNATURE, signature);
        return headers;
    }

    @Test
    void signatureIsStableHex() {
        String first = signer.sign(BODY, 1_700_000_000_000L);
        assertEquals(first, signer.sign(BODY, 1_700_000_000_000L));
        assertEquals(64, first.length());
        assertTrue(first.matches("[0-9a-f]{64}"));
    }

    @Test
    @DisplayName("报文或时间戳任一变化，签名都必须变")
    void signatureDependsOnBodyAndTimestamp() {
        assertNotEquals(signer.sign(BODY, 1L), signer.sign(BODY + " ", 1L));
        assertNotEquals(signer.sign(BODY, 1L), signer.sign(BODY, 2L));
    }

    @Test
    void validCallbackReturnsTimestamp() {
        long now = System.currentTimeMillis();
        assertEquals(now, signer.verify(BODY, headers(String.valueOf(now), signer.sign(BODY, now))));
    }

    @Test
    void headerNamesAreCaseInsensitive() {
        long now = System.currentTimeMillis();
        Map<String, String> headers = new HashMap<>();
        headers.put("x-pay-timestamp", String.valueOf(now));
        headers.put("X-PAY-SIGNATURE", signer.sign(BODY, now));
        assertEquals(now, signer.verify(BODY, headers));
    }

    @Test
    void missingHeadersRejected() {
        BizException empty = assertThrows(BizException.class, () -> signer.verify(BODY, Map.of()));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), empty.getCode());
        assertEquals("缺少签名头", empty.getMessage());
        assertThrows(BizException.class, () -> signer.verify(BODY, null));
    }

    @Test
    void nonNumericTimestampRejected() {
        BizException e = assertThrows(BizException.class,
                () -> signer.verify(BODY, headers("not-a-number", "00")));
        assertEquals("时间戳格式错误", e.getMessage());
    }

    @Test
    @DisplayName("超出防重放窗口的时间戳一律拒绝")
    void timestampOutsideWindowRejected() {
        long stale = System.currentTimeMillis() - 301_000L;
        BizException e = assertThrows(BizException.class,
                () -> signer.verify(BODY, headers(String.valueOf(stale), signer.sign(BODY, stale))));
        assertEquals("签名已过期", e.getMessage());
    }

    @Test
    @DisplayName("窗口内允许少量时钟偏差，未来时间戳不能直接拒")
    void futureTimestampWithinWindowAccepted() {
        long future = System.currentTimeMillis() + 10_000L;
        assertEquals(future, signer.verify(BODY, headers(String.valueOf(future), signer.sign(BODY, future))));
    }

    @Test
    @DisplayName("报文体被改一个金额，原签名必须失效")
    void tamperedBodyRejected() {
        long now = System.currentTimeMillis();
        BizException e = assertThrows(BizException.class,
                () -> signer.verify(BODY.replace("12.34", "0.01"),
                        headers(String.valueOf(now), signer.sign(BODY, now))));
        assertEquals("验签失败", e.getMessage());
    }

    @Test
    void wrongSignatureRejected() {
        long now = System.currentTimeMillis();
        BizException e = assertThrows(BizException.class,
                () -> signer.verify(BODY, headers(String.valueOf(now), "deadbeef")));
        assertEquals("验签失败", e.getMessage());
    }
}
